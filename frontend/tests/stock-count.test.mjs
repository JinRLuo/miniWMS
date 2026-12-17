import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import ts from 'typescript'
import { parse, compileScript } from '@vue/compiler-sfc'
import { createRenderer, h } from 'vue'
function moduleUrl(source, replacements = {}) {
  for (const [from, to] of Object.entries({ vue: import.meta.resolve('vue'), ...replacements })) source = source.replaceAll("'" + from + "'", JSON.stringify(to))
  const { outputText } = ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 } })
  return 'data:text/javascript;base64,' + Buffer.from(outputText).toString('base64')
}
const read = name => readFileSync(new URL('../src/' + name, import.meta.url), 'utf8')
const weight = moduleUrl(read('weight.ts'), { './weight-values': moduleUrl(read('weight-values.ts')) })
const api = moduleUrl(`export class ApiError extends Error {};
export const api = (...args) => globalThis.stockCountTestApi(...args);
export const errorMessage = error => error.message`)
const stub = moduleUrl('export default {}')
const source = read('components/StockForm.vue').replace('</script>', `defineExpose({ quantity, pieceCount, mode, source, target, validation, canSubmit, remainingPieces, submit, send, pending, result, operations });\n</script>`)
const { descriptor } = parse(source)
const { default: StockForm } = await import(moduleUrl(compileScript(descriptor, { id: 'stock-count-test' }).content, {
  '../model': moduleUrl(read('model.ts')), '../api': api, '../weight': weight, '../features': moduleUrl('export const showTransfers = true'),
  './AppSelect.vue': stub, './WeightInput.vue': stub, 'lucide-vue-next': import.meta.resolve('lucide-vue-next'),
}))
StockForm.render = () => null
const renderer = createRenderer({ createElement: type => ({ type }), createComment: () => ({}), insert() {}, remove() {}, parentNode: () => null, nextSibling: () => null })
const slot = { id: 5, productId: 7, quantity: 5, pieceCount: 147, headCount: 33.125, active: true, productActive: true, unit: '斤' }
function mount(overrides = {}, warehouse = 'FISH_MAW', props = {}) {
  let form
  const app = renderer.createApp({ render: () => h(StockForm, { ref: value => { form = value }, slots: [{ ...slot, ...overrides }], products: [], mobile: false,
    appName: '测试商家', initialMode: 'IN', token: null, warehouse: { id: 2, type: warehouse }, initialSlotId: 5, ...props }) })
  app.mount({})
  return { get form() { return form }, close: () => app.unmount() }
}
test('fish requires both fields and sends the actual entered count independently of the head specification', async () => {
  const mounted = mount()
  try {
    const form = mounted.form
    form.quantity = 1.125
    assert.equal(form.canSubmit, false)
    form.pieceCount = 17
    assert.equal(form.canSubmit, true)
    assert.equal(form.remainingPieces, 164)
    let sent
    globalThis.stockCountTestApi = async (path, body) => { sent = { path, body }; return { documentNo: 'IN-actual', changes: [] } }
    await form.submit()
    assert.equal(sent.body.quantity, 1.125)
    assert.equal(sent.body.pieceCount, 17)
    assert.equal(form.quantity, '')
    assert.equal(form.pieceCount, '')
    form.quantity = 1; form.pieceCount = 5; form.operations('OUT')
    assert.equal(form.quantity, '')
    assert.equal(form.pieceCount, '')
  } finally { mounted.close() }
})
test('unknown counts, fractional counts and overdrawing either balance stop fish submission', () => {
  const mounted = mount()
  try {
    const form = mounted.form
    form.quantity = 1; form.pieceCount = 1.5
    assert.match(form.validation, /整数/)
    form.operations('OUT'); form.quantity = 1; form.pieceCount = 148
    assert.match(form.validation, /超过当前个数/)
    form.quantity = 5; form.pieceCount = 1
    assert.match(form.validation, /同时清零/)
  } finally { mounted.close() }
  const unknown = mount({ pieceCount: null })
  try { assert.match(unknown.form.validation, /待盘点/) } finally { unknown.close() }
})
test('an unconfirmed retry keeps the original count and snack requests omit fish counts', async () => {
  const mounted = mount()
  try {
    const form = mounted.form
    form.quantity = 1; form.pieceCount = 9
    globalThis.stockCountTestApi = async () => { throw new Error('network') }
    await form.submit()
    const saved = { ...form.pending.body }
    form.pieceCount = 99
    globalThis.stockCountTestApi = async (path, body) => { assert.deepEqual(body, saved); return { documentNo: 'retry', changes: [] } }
    await form.send()
    assert.equal(form.pending, undefined)
  } finally { mounted.close() }
  const snack = mount({ headCount: null, pieceCount: null }, 'GENERAL')
  try {
    snack.form.quantity = 2
    assert.equal(snack.form.canSubmit, true)
    globalThis.stockCountTestApi = async (path, body) => { assert.equal(Object.hasOwn(body, 'pieceCount'), false); return { documentNo: 'snack', changes: [] } }
    await snack.form.submit()
  } finally { snack.close() }
})

test('a confirmed write that still needs a balance refresh blocks another submission', async () => {
  const mounted = mount({}, 'FISH_MAW', { stockNeedsRefresh: true })
  try {
    const form = mounted.form
    form.quantity = 1
    form.pieceCount = 9
    assert.equal(form.canSubmit, false)
    await form.submit()
    assert.equal(form.pending, undefined)
  } finally { mounted.close() }
})
