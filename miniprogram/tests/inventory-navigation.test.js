const { test, beforeEach } = require('node:test')
const assert = require('node:assert/strict')
const { fresh, mockWx, loadPage } = require('./helpers')
let app
beforeEach(() => {
  fresh(); mockWx()
  app = { user: { id: 3, role: 'ADMIN' }, warehouse: { id: 2, type: 'FISH_MAW' }, preferences: { weightUnit: 'GRAM' }, ready: async () => {} }
  global.getApp = () => app
  require('../app/utils/api').setWarehouse(2)
})
const tap = dataset => ({ currentTarget: { dataset } })
const input = value => ({ detail: { value } })
function fixture() {
  const shelves = [{ id: 10, code: 'G01', name: '门口货架' }, { id: 20, code: 'G02', name: '里侧货架' }]
  const products = [{ id: 7, name: '白花 · 33头', sku: 'BH33', quantity: 2, unit: '斤', warningLevel: 3, active: true }]
  const slots = Array.from({ length: 90 }, (_, i) => ({
    id: i + 1, warehouseId: 2, shelfId: i < 60 ? 10 : 20, shelfCode: i < 60 ? 'G01' : 'G02',
    code: (i < 60 ? 'G01' : 'G02') + '-' + String(i + 1).padStart(2, '0'),
    productId: i < 80 ? 7 : null, productName: i < 80 ? '白花 · 33头' : null,
    quantity: i < 70 ? 2 : 0, unit: '斤', headCount: i < 80 ? 33 : null, active: true,
  }))
  wx.request = options => options.success({ statusCode: 200, data:
    options.url.includes('/products') ? products : options.url.includes('/slots') ? slots : shelves })
}
test('shelf navigation, stock filters and search can find entries beyond the first 40 without leaking filters to products', async () => {
  fixture()
  const page = loadPage('pages/inventory/index.js')
  await page.load()
  assert.equal(page.data.count, 90)
  assert.equal(page.data.shown.length, 40)
  page.more(); page.more()
  assert.equal(page.data.shown.length, 90)
  assert.equal(page.data.hasMore, false)
  page.scrolled({ detail: { scrollTop: 1500 } })
  page.chooseShelf(tap({ index: '2' }))
  assert.equal(page.data.count, 30)
  assert.equal(page.data.shelves[2].slotCount, 30)
  assert.equal(page.data.scrollTop, 0)
  assert.ok(page.data.shown.every(row => row.shelfId === 20))
  page.state(tap({ state: 'BOUND' }))
  assert.equal(page.data.count, 10)
  assert.ok(page.data.shown.every(row => row.productId && row.quantity === 0))
  page.state(tap({ state: 'EMPTY' }))
  assert.equal(page.data.count, 10)
  assert.ok(page.data.shown.every(row => !row.productId))
  page.state(tap({ state: 'STOCKED' }))
  assert.equal(page.data.count, 10)
  page.search(input('G02-69'))
  assert.deepEqual(page.data.shown.map(row => row.id), [69])
  page.expand(tap({ id: '69' }))
  assert.equal(page.data.expandedId, 69)
  page.clearSearch()
  assert.equal(page.data.expandedId, null)
  page.state(tap({ state: 'ALL' }))
  page.chooseShelf(tap({ index: '0' }))
  page.search(input('里侧'))
  assert.equal(page.data.count, 30)
  page.clearSearch()
  page.state(tap({ state: 'EMPTY' }))
  page.tab(tap({ tab: 'product' }))
  assert.equal(page.data.count, 1)
  page.low(input(true))
  assert.equal(page.data.shown[0].name, '白花 · 33头')
})
test('refresh clears a stale shelf selection after switching warehouses and stops the indicator on failure', async () => {
  fixture()
  const page = loadPage('pages/inventory/index.js')
  await page.load()
  page.chooseShelf(tap({ index: 2 }))
  app.warehouse = { id: 1, type: 'GENERAL' }
  wx.request = options => options.success({ statusCode: 200, data: options.url.includes('/shelves') ? [{ id: 30, code: 'A01', name: '零食架' }] : [] })
  await page.onPullDownRefresh()
  assert.equal(page.data.shelf, '')
  assert.equal(page.data.slotLabel, '货架层')
  assert.equal(page.data.count, 0)
  assert.equal(page.data.refreshing, false)
  wx.request = options => options.fail({ errMsg: 'offline' })
  await page.onPullDownRefresh()
  assert.equal(page.data.loading, false)
  assert.equal(page.data.refreshing, false)
  assert.ok(page.data.error)
})
