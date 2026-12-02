const { test, beforeEach } = require('node:test')
const assert = require('node:assert/strict')
const { fresh, mockWx, loadPage } = require('./helpers')
const slot = { id: 5, productId: 7, code: 'YJ01-01-01', quantity: 5, pieceCount: null, active: true,
  warehouseId: 2, unit: '斤', variety: '白花', headCount: 33.125, productName: '白花 · 33.125头' }
let app
beforeEach(() => {
  fresh(); mockWx()
  app = { user: { id: 3, role: 'ADMIN' }, warehouse: { id: 2, type: 'FISH_MAW' }, preferences: { weightUnit: 'JIN' }, ready: async () => {} }
  global.getApp = () => app
  require('../app/utils/api').setWarehouse(2)
})
const input = (field, value) => ({ currentTarget: { dataset: { field } }, detail: { value } })
test('inventory keeps old counts unknown and sends actual counts with the original stock snapshot', async () => {
  let recorded
  wx.request = options => {
    if (options.method === 'PUT') {
      assert.equal(app._stockBusy, true)
      recorded = options.data
      options.success({ statusCode: 200, data: { ...slot, pieceCount: recorded.pieceCount } })
    } else if (options.url.includes('/auth/csrf')) options.success({ statusCode: 200, data: { token: 'csrf' } })
    else if (options.url.includes('/products')) options.success({ statusCode: 200, data: [{ id: 7, quantity: 5, pieceCount: null, unit: '斤', headCount: 33.125 }] })
    else if (options.url.includes('/slots')) options.success({ statusCode: 200, data: [slot] })
    else if (options.url.includes('/shelves')) options.success({ statusCode: 200, data: [] })
  }
  const page = loadPage('pages/inventory/index.js')
  await page.load()
  assert.equal(page.data.shown[0].pieces, '个数待盘点')
  page.count({ currentTarget: { dataset: { id: 5 } } })
  page.countInput(input('pieceCount', '143'))
  page.countInput(input('note', '  期初实点  '))
  await page.saveCount()
  assert.deepEqual(recorded, { productId: 7, pieceCount: 143, expectedQuantity: 5, expectedPieceCount: null, note: '期初实点' })
  assert.equal(app._stockBusy, false)
  assert.equal(page.data.countSlot, null)
})
test('switching warehouses invalidates an open physical count before it can submit', async () => {
  const page = loadPage('pages/inventory/index.js')
  page.setData({ countSlot: slot, countForm: { pieceCount: '143', note: '实点' } })
  app.warehouse = { id: 1, type: 'GENERAL' }
  wx.request = () => { throw new Error('must not submit') }
  await page.saveCount()
  assert.equal(page.data.countSlot, null)
  assert.match(page.data.error, /仓库已切换/)
})

test('fish unit prices appear in both slot and product inventory and use the same 500g base in metric mode', async () => {
  app.preferences.weightUnit = 'GRAM'
  wx.request = options => {
    let data
    if (options.url.includes('/products')) data = [{ id: 7, name: '白花', quantity: 5, pieceCount: 100, unit: '斤', unitPrice: 128.5, headCount: 33 }]
    else if (options.url.includes('/slots')) data = [{ ...slot, unitPrice: 128.5 }]
    else if (options.url.includes('/shelves')) data = []
    else assert.fail('unexpected request')
    options.success({ statusCode: 200, data })
  }
  const page = loadPage('pages/inventory/index.js')
  await page.load()
  assert.equal(page.data.shown[0].unitPriceLabel, '128.50 元/500g')
  assert.equal(page.data.shown[0].amount, '2.5 kg')
  page.tab({ currentTarget: { dataset: { tab: 'product' } } })
  assert.equal(page.data.shown[0].unitPriceLabel, '128.50 元/500g')
  app.preferences.weightUnit = 'JIN'
  await page.load()
  assert.equal(page.data.shown[0].unitPriceLabel, '128.50 元/斤')
  page.tab({ currentTarget: { dataset: { tab: 'slot' } } })
  assert.equal(page.data.shown[0].unitPriceLabel, '128.50 元/斤')
  const { unitPriceText } = require('../app/utils/model')
  assert.equal(unitPriceText(null, 'JIN'), '未设置')
  assert.equal(unitPriceText(0, 'GRAM'), '0.00 元/500g')
})
