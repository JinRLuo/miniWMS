import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import ts from 'typescript'
import { parse, compileScript } from '@vue/compiler-sfc'
import { createRenderer, h, nextTick, provide, ref } from 'vue'

const vueUrl = import.meta.resolve('vue')
function moduleUrl(source, replacements = {}) {
  for (const [from, to] of Object.entries({ vue: vueUrl, ...replacements }))
    source = source.replaceAll("'" + from + "'", JSON.stringify(to)).replaceAll('"' + from + '"', JSON.stringify(to))
  const { outputText } = ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 } })
  return 'data:text/javascript;base64,' + Buffer.from(outputText).toString('base64')
}
const valuesUrl = moduleUrl(readFileSync(new URL('../src/weight-values.ts', import.meta.url), 'utf8'))
const weightUrl = moduleUrl(readFileSync(new URL('../src/weight.ts', import.meta.url), 'utf8'), { './weight-values': valuesUrl })
const { weightUnitKey } = await import(weightUrl)
// Menu positioning belongs to AppSelect; exercise its controlled value/event contract here.
const selectUrl = moduleUrl(`import { defineComponent, h } from 'vue'
export default defineComponent({
  props: ['modelValue', 'options', 'label'], emits: ['update:modelValue'],
  setup(props, { emit }) {
    return () => h('div', {}, [
      h('button', { role: 'combobox', value: props.modelValue, 'aria-label': props.label }),
      ...props.options.map(option => h('button', { role: 'option', value: option.value,
        onClick: () => emit('update:modelValue', option.value) }, option.label))
    ])
  }
})`)
const { descriptor } = parse(readFileSync(new URL('../src/components/WeightInput.vue', import.meta.url), 'utf8'))
const componentSource = compileScript(descriptor, { id: 'weight-input-test', inlineTemplate: true }).content
const { default: WeightInput } = await import(moduleUrl(componentSource, { '../weight': weightUrl, '../weight-values': valuesUrl, './AppSelect.vue': selectUrl }))

// A Vue renderer with an in-memory host tests component bindings and events without a browser dependency.
function node(type, text = '') {
  return { type, text, props: {}, children: [], parent: null, value: '', validationMessage: '',
    setCustomValidity(message) { this.validationMessage = message }, reportValidity() { return !this.validationMessage } }
}
function mount(initial = '', options = {}) {
  const renderer = createRenderer({
    createElement: type => node(type), createText: text => node('#text', text), createComment: text => node('#comment', text),
    setText: (el, text) => { el.text = text }, setElementText: (el, text) => { el.text = text },
    parentNode: el => el.parent, nextSibling: el => el.parent?.children[el.parent.children.indexOf(el) + 1] || null,
    insert(el, parent, anchor) {
      if (el.parent) el.parent.children.splice(el.parent.children.indexOf(el), 1)
      const index = anchor ? parent.children.indexOf(anchor) : -1
      parent.children.splice(index < 0 ? parent.children.length : index, 0, el); el.parent = parent
    },
    remove(el) { el.parent.children.splice(el.parent.children.indexOf(el), 1) },
    patchProp(el, key, previous, value) { el.props[key] = value; if (key === 'value') el.value = value },
  })
  const quantity = ref(initial), preference = ref('GRAM'), root = node('root')
  const app = renderer.createApp({ setup() {
    provide(weightUnitKey, preference)
    return () => h(WeightInput, { id: 'quantity', label: '操作重量', required: true, ...options,
      modelValue: quantity.value, 'onUpdate:modelValue': value => { quantity.value = value } })
  } })
  app.mount(root)
  const find = (match, el = root) => (typeof match === 'string' ? el.type === match : match(el)) ? el : el.children.map(child => find(match, child)).find(Boolean)
  return { quantity, preference, app, input: () => find('input'), select: () => find(el => el.props.role === 'combobox'),
    async enter(value) { const input = find('input'); input.value = value; input.props.onInput({ target: input }); await nextTick() },
    async choose(value) { find(el => el.props.role === 'option' && el.value === value).props.onClick(); await nextTick() } }
}

test('weight field defaults to grams and switches both directions without changing the bound jin quantity', async () => {
  const form = mount()
  try {
    assert.equal(form.select().value, 'GRAM')
    assert.equal(form.input().props.step, 0.5)
    await form.enter('1500.5')
    assert.equal(form.quantity.value, 3.001)
    await form.choose('KILOGRAM')
    assert.equal(form.input().value, '1.5005')
    assert.equal(form.input().props.step, 0.0005)
    assert.equal(form.quantity.value, 3.001)
    await form.choose('GRAM')
    assert.equal(form.input().value, '1500.5')
    assert.equal(form.quantity.value, 3.001)
  } finally { form.app.unmount() }
})

test('invalid precision remains invalid and cannot be rounded away by changing units', async () => {
  const form = mount()
  try {
    await form.enter('0.1')
    assert.match(form.input().validationMessage, /0.5g/)
    await form.choose('KILOGRAM')
    assert.equal(form.select().value, 'GRAM')
    assert.equal(form.input().value, '0.1')
    await form.enter('0.5')
    await form.choose('KILOGRAM')
    assert.equal(form.input().value, '0.0005')
    assert.equal(form.quantity.value, 0.001)
    assert.equal(form.input().validationMessage, '')
  } finally { form.app.unmount() }
})

test('external model and preference changes preserve the same physical weight and zero warning values', async () => {
  const form = mount(0, { allowZero: true })
  try {
    assert.equal(form.input().value, '0')
    assert.equal(form.input().props.min, 0)
    form.quantity.value = 2.001; await nextTick()
    assert.equal(form.input().value, '1000.5')
    await form.choose('KILOGRAM')
    assert.equal(form.input().value, '1.0005')
    form.preference.value = 'JIN'; await nextTick()
    assert.equal(form.input().value, '2.001')
    assert.equal(form.select(), undefined)
    form.preference.value = 'GRAM'; await nextTick()
    assert.equal(form.select().value, 'GRAM')
    assert.equal(form.input().value, '1000.5')
  } finally { form.app.unmount() }
})
