import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import ts from 'typescript'
import { parse, compileScript } from '@vue/compiler-sfc'
import { createRenderer, h, nextTick } from 'vue'

function moduleUrl(source, replacements = {}) {
  for (const [from, to] of Object.entries({ vue: import.meta.resolve('vue'), ...replacements }))
    source = source.replaceAll("'" + from + "'", JSON.stringify(to))
  const { outputText } = ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 } })
  return 'data:text/javascript;base64,' + Buffer.from(outputText).toString('base64')
}

const read = name => readFileSync(new URL('../src/' + name, import.meta.url), 'utf8')
const stub = moduleUrl('export default {}')
const model = moduleUrl(read('model.ts'))
const weight = moduleUrl(read('weight.ts'), { './weight-values': moduleUrl(read('weight-values.ts')) })
const lucide = import.meta.resolve('lucide-vue-next')
const renderer = createRenderer({ createElement: type => ({ type }), createComment: () => ({}), insert() {}, remove() {}, parentNode: () => null, nextSibling: () => null })

test('Warehouses view applies presets and creates a custom floor-stack dry goods warehouse', async () => {
  const api = moduleUrl('export const api = (...args) => globalThis.customWarehouseApi(...args); export const errorMessage = e => e.message')
  const source = read('components/Warehouses.vue').replace('</script>', 'defineExpose({ load, open, applyPreset, presets, form, save, dialog, warehouses });\n</script>')
  const { default: WarehousesView } = await import(moduleUrl(compileScript(parse(source).descriptor, { id: 'warehouses-test' }).content, {
    '../api': api, '../model': model, './AppSelect.vue': stub, 'lucide-vue-next': lucide,
  }))
  WarehousesView.render = () => null

  let submitted, changed = 0
  globalThis.customWarehouseApi = async (path, body, method) => {
    if (path === '/admin/warehouses' && method === undefined) return [{ id: 1, name: '零食仓库', type: 'GENERAL', defaultStorageType: 'SHELF_LAYER', active: true }]
    if (path === '/admin/users') return [{ id: 1, displayName: '管理员', active: true, approved: true }]
    submitted = { path, body: JSON.parse(JSON.stringify(body)), method }
    return { id: 3, ...body }
  }
  let view
  const app = renderer.createApp({ render: () => h(WarehousesView, { currentUserId: 1, currentWarehouseId: 1, ref: v => { view = v }, onChanged: () => { changed++ } }) })
  app.mount({})
  try {
    await view.load()
    view.dialog = { showModal() {}, close() {} }
    view.open()
    view.applyPreset(view.presets[0])
    view.form.name = '干货仓库'
    await view.save()
    assert.equal(submitted.path, '/admin/warehouses')
    assert.equal(submitted.method, 'POST')
    assert.equal(submitted.body.name, '干货仓库')
    assert.equal(submitted.body.type, 'GENERAL')
    assert.equal(submitted.body.defaultStorageType, 'FLOOR_STACK')
    assert.equal(submitted.body.dashboardUnit, 'WEIGHT')
    assert.deepEqual(submitted.body.userIds, [1])
    assert.equal(changed, 1)
  } finally { app.unmount(); delete globalThis.customWarehouseApi }
})

test('CatalogView supports weight products, mandatory unitWeight for count products, optional prices, mixed storage types and Option B unbind', async () => {
  const api = moduleUrl('export class ApiError extends Error {}; export const api = (...args) => globalThis.customCatalogApi(...args); export const errorMessage = e => e.message')
  const source = read('components/CatalogView.vue').replace('</script>', 'defineExpose({ productForm, shelfForm, floorSlotCount, layerCells, editProduct, editShelf, setMeasureType, save, slotAction, confirmSlotAction, dialog });\n</script>')
  const { default: CatalogView } = await import(moduleUrl(compileScript(parse(source).descriptor, { id: 'custom-catalog-test' }).content, {
    '../api': api, '../model': model, '../weight': weight, './FishShelfBoard.vue': stub, './LabelPrinter.vue': stub, './AppSelect.vue': stub, './WeightInput.vue': stub, 'lucide-vue-next': lucide,
  }))
  CatalogView.render = () => null

  let submitted
  globalThis.customCatalogApi = async (path, body, method) => { submitted = { path, body: body ? JSON.parse(JSON.stringify(body)) : undefined, method } }
  const dryWarehouse = { id: 3, name: '干货仓库', type: 'GENERAL', defaultStorageType: 'FLOOR_STACK', dashboardUnit: 'WEIGHT', active: true }
  const slots = [{ id: 20, shelfId: 5, layerNo: 1, cellNo: 1, code: 'D01-01', productId: 9, productName: '新疆红枣', unit: '斤', measureType: 'WEIGHT', unitWeight: 1, quantity: 4.5, headCount: null, pieceCount: null, active: true, productActive: true }]
  let view
  const app = renderer.createApp({ render: () => h(CatalogView, { ref: v => { view = v }, page: 'products', products: [], shelves: [], slots, user: { role: 'ADMIN' }, mobile: false, warehouse: dryWarehouse }) })
  app.mount({})
  try {
    view.dialog = { open: false, showModal() { this.open = true }, close() { this.open = false } }
    view.editProduct()
    await nextTick()
    view.setMeasureType('WEIGHT')
    view.productForm.sku = ''
    view.productForm.name = '新疆红枣'
    view.productForm.unitPrice = 28.5
    view.productForm.warningLevel = 2.5
    await view.save()
    assert.equal(submitted.path, '/products')
    assert.match(submitted.body.sku, /^SKU-[0-9A-F-]{12}$/)
    assert.equal(submitted.body.measureType, 'WEIGHT')
    assert.equal(submitted.body.unit, '斤')
    assert.equal(submitted.body.unitWeight, 1)
    assert.equal(submitted.body.unitPrice, 28.5)
    assert.equal(submitted.body.warningLevel, 2.5)

    // COUNT product in WEIGHT dashboard warehouse sends unitWeight
    view.editProduct()
    await nextTick()
    view.setMeasureType('COUNT')
    view.productForm.sku = ''
    view.productForm.name = '生抽 500g/瓶'
    view.productForm.unit = '瓶'
    view.productForm.unitWeight = 1
    await view.save()
    assert.equal(submitted.path, '/products')
    assert.equal(submitted.body.measureType, 'COUNT')
    assert.equal(submitted.body.unit, '瓶')
    assert.equal(submitted.body.unitWeight, 1)

    // Create FLOOR_STACK shelf
    view.editShelf()
    await nextTick()
    assert.equal(view.shelfForm.storageType, 'FLOOR_STACK')
    view.shelfForm.code = 'D01'
    view.shelfForm.name = '干货地堆A区'
    view.floorSlotCount = 8
    await view.save()
    assert.equal(submitted.path, '/shelves')
    assert.equal(submitted.body.storageType, 'FLOOR_STACK')
    assert.equal(submitted.body.layerCount, 1)
    assert.deepEqual(submitted.body.cellCounts, [8])

    // Option B unbind on dry goods weight slot omits pieceCount
    view.slotAction(slots[0], 'unbind')
    await nextTick()
    await view.confirmSlotAction()
    assert.equal(submitted.path, '/slots/20/unbind')
    assert.equal(submitted.body.expectedQuantity, 4.5)
    assert.equal(submitted.body.expectedPieceCount, null)
    assert.equal(Object.hasOwn(submitted.body, 'pieceCount'), false)
  } finally { app.unmount(); delete globalThis.customCatalogApi }
})

test('StockForm handles mixed weight and count slots in dry goods warehouse without fish piece counts', async () => {
  const api = moduleUrl('export class ApiError extends Error {}; export const api = (...args) => globalThis.customStockApi(...args); export const errorMessage = e => e.message')
  const source = read('components/StockForm.vue').replace('</script>', 'defineExpose({ source, quantity, isWeight, tracksPieces, validation, canSubmit, submit });\n</script>')
  const { default: StockForm } = await import(moduleUrl(compileScript(parse(source).descriptor, { id: 'custom-stock-test' }).content, {
    '../api': api, '../model': model, '../weight': weight, '../features': moduleUrl('export const showTransfers = false'),
    './AppSelect.vue': stub, './WeightInput.vue': stub, 'lucide-vue-next': lucide,
  }))
  StockForm.render = () => null

  let submitted
  globalThis.customStockApi = async (path, body) => { submitted = { path, body }; return { documentNo: 'IN-1', changes: [] } }
  const dryWarehouse = { id: 3, name: '干货仓库', type: 'GENERAL', defaultStorageType: 'FLOOR_STACK' }
  const slots = [
    { id: 1, shelfCode: 'D01', layerNo: 1, cellNo: 1, code: 'D01-01', productId: 10, productName: '红枣', unit: '斤', measureType: 'WEIGHT', quantity: 5, headCount: null, pieceCount: null, active: true, productActive: true },
    { id: 2, shelfCode: 'S01', layerNo: 1, cellNo: 1, code: 'S01-1', productId: 11, productName: '酱油', unit: '瓶', measureType: 'COUNT', quantity: 10, headCount: null, pieceCount: null, active: true, productActive: true },
  ]
  let form
  const app = renderer.createApp({ render: () => h(StockForm, { ref: v => { form = v }, slots, products: [], mobile: false, appName: '测试商家', initialMode: 'IN', token: null, warehouse: dryWarehouse, initialSlotId: 1 }) })
  app.mount({})
  try {
    assert.equal(form.isWeight, true)
    assert.equal(form.tracksPieces, false)
    form.quantity = 1.25
    assert.equal(form.canSubmit, true)
    await form.submit()
    assert.equal(submitted.body.quantity, 1.25)
    assert.equal(Object.hasOwn(submitted.body, 'pieceCount'), false)

    form.source = 2
    await nextTick()
    assert.equal(form.isWeight, false)
    form.quantity = 1.5
    assert.match(form.validation, /整数/)
    form.quantity = 3
    assert.equal(form.canSubmit, true)
  } finally { app.unmount(); delete globalThis.customStockApi }
})
