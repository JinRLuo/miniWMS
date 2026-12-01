import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import ts from 'typescript'
import { parse, compileScript } from '@vue/compiler-sfc'
import { createRenderer, h, ref, nextTick } from 'vue'

function moduleUrl(source, replacements = {}) {
  for (const [from, to] of Object.entries({ vue: import.meta.resolve('vue'), ...replacements })) source = source.replaceAll("'" + from + "'", JSON.stringify(to))
  const { outputText } = ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 } })
  return 'data:text/javascript;base64,' + Buffer.from(outputText).toString('base64')
}
const read = name => readFileSync(new URL('../src/' + name, import.meta.url), 'utf8')
const weight = moduleUrl(read('weight.ts'), { './weight-values': moduleUrl(read('weight-values.ts')) })
const api = moduleUrl(`export class ApiError extends Error {};
export const api = (...args) => globalThis.catalogHeadTestApi(...args);
export const errorMessage = error => error.message`)
const stub = moduleUrl('export default {}')
const source = read('components/CatalogView.vue').replace('</script>', 'defineExpose({ productForm, editProduct, save, dialog, varietyLocked, slotAction, confirmSlotAction, actionSlot, unbindPieces, actionNote, pendingUnbind, error, close, editShelf, layerCells });\n</script>')
const { descriptor } = parse(source)
const { default: Catalog } = await import(moduleUrl(compileScript(descriptor, { id: 'catalog-head-test' }).content, {
  '../model': moduleUrl(read('model.ts')), '../api': api, '../weight': weight,
  './FishShelfBoard.vue': stub, './AppSelect.vue': stub, './WeightInput.vue': stub,
  'lucide-vue-next': import.meta.resolve('lucide-vue-next'),
}))
Catalog.render = () => null
const renderer = createRenderer({ createElement: type => ({ type }), createComment: () => ({}), insert() {}, remove() {}, parentNode: () => null, nextSibling: () => null })

test('a stocked product can submit corrected decimal heads and refreshing locked metadata keeps unsaved heads', async () => {
  const product = { id: 7, sku: 'EXISTING-FISH', name: '白花 · 33头', variety: '白花', headCount: 33,
    unit: '斤', quantity: 5, pieceCount: 147, active: true, specificationLocked: true }
  const products = ref([product])
  let form, submitted
  const app = renderer.createApp({ render: () => h(Catalog, { ref: value => { form = value }, products: products.value,
    shelves: [], slots: [], page: 'products', user: { role: 'ADMIN' }, mobile: false, warehouse: { id: 2, type: 'FISH_MAW' } }) })
  app.mount({})
  try {
    form.dialog = { open: false, showModal() { this.open = true }, close() { this.open = false } }
    form.editProduct(product)
    await nextTick()
    assert.equal(form.varietyLocked, true)
    form.productForm.headCount = 33.5
    products.value = [{ ...product, note: '后台刷新' }]
    await nextTick()
    assert.equal(form.productForm.headCount, 33.5)
    assert.equal(form.productForm.variety, '白花')
    globalThis.catalogHeadTestApi = async (path, body, method) => { submitted = { path, body, method } }
    await form.save()
    assert.equal(submitted.path, '/products/7')
    assert.equal(submitted.method, 'PUT')
    assert.equal(submitted.body.headCount, 33.5)
    assert.equal(submitted.body.name, '白花 · 33.5头')
    assert.equal(Object.hasOwn(submitted.body, 'quantity'), false)
    assert.equal(Object.hasOwn(submitted.body, 'pieceCount'), false)
  } finally { app.unmount() }
})

function mountSlotCatalog() {
  let form
  const slots = [{ id: 5, shelfId: 1, layerNo: 1, productId: 7, quantity: 2.5, pieceCount: 73, code: 'F01-01-01', productName: '白花 · 33.5头' }]
  const app = renderer.createApp({ render: () => h(Catalog, { ref: value => { form = value }, products: [],
    shelves: [], slots, page: 'shelves', user: { role: 'ADMIN' }, mobile: false, warehouse: { id: 2, type: 'FISH_MAW' } }) })
  app.mount({})
  form.dialog = { open: false, showModal() { this.open = true }, close() { this.open = false } }
  return { form, slots, close: () => app.unmount() }
}

test('unbind confirmation keeps the original stock snapshot and request ID after a lost response', async () => {
  const mounted = mountSlotCatalog()
  try {
    const { form, slots } = mounted
    form.slotAction(slots[0], 'unbind')
    await nextTick()
    let original
    globalThis.catalogHeadTestApi = async (path, body) => { original = { path, body: JSON.parse(JSON.stringify(body)) }; throw new Error('timeout') }
    await form.confirmSlotAction()
    assert.equal(original.body.expectedQuantity, 2.5)
    assert.equal(original.body.expectedPieceCount, 73)
    assert.match(form.error, /尚未确认/)
    form.close()
    assert.equal(form.dialog.open, true)
    form.actionNote = 'cannot alter pending request'
    globalThis.catalogHeadTestApi = async (path, body) => { assert.equal(path, original.path); assert.deepEqual(JSON.parse(JSON.stringify(body)), original.body) }
    await form.confirmSlotAction()
    assert.equal(form.pendingUnbind, undefined)
    assert.equal(form.dialog.open, false)
  } finally { mounted.close() }
})

test('legacy unknown pieces require input and empty-cell deletion uses DELETE', async () => {
  const mounted = mountSlotCatalog()
  try {
    const { form, slots } = mounted
    form.slotAction({ ...slots[0], pieceCount: null }, 'unbind')
    await nextTick()
    globalThis.catalogHeadTestApi = async () => assert.fail('missing actual pieces must not submit')
    await form.confirmSlotAction()
    assert.match(form.error, /实际剩余个数/)
    form.unbindPieces = 37
    globalThis.catalogHeadTestApi = async (path, body) => { assert.equal(body.pieceCount, 37); assert.equal(body.expectedPieceCount, null) }
    await form.confirmSlotAction()
    form.slotAction({ ...slots[0], productId: null, quantity: 0, pieceCount: null }, 'delete')
    await nextTick()
    globalThis.catalogHeadTestApi = async (path, body, method) => { assert.equal(path, '/slots/5'); assert.equal(body, undefined); assert.equal(method, 'DELETE') }
    await form.confirmSlotAction()
    form.editShelf({ id: 2, code: 'EMPTY', name: 'Empty layer', layerCount: 1 })
    await nextTick()
    assert.deepEqual([...form.layerCells], [0])
  } finally { mounted.close() }
})
