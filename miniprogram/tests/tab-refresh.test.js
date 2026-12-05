const { test, beforeEach } = require('node:test')
const assert = require('node:assert/strict')
const { fresh, mockWx, loadPage } = require('./helpers')

let app, stock, requests, held
const tick = () => new Promise(resolve => setImmediate(resolve))

beforeEach(() => {
  fresh()
  app = { user: { id: 1, role: 'ADMIN' }, warehouse: { id: 2, type: 'FISH_MAW' },
    preferences: { weightUnit: 'JIN' }, ready: async () => {} }
  global.getApp = () => app
  stock = { id: 1, warehouseId: 2, code: 'A1', productId: 5, productActive: true, active: true,
    unit: '斤', quantity: 5, pieceCount: 10, headCount: 2, warningLevel: null }
  requests = []
  held = new Map()
  mockWx(request => {
    const url = new URL(request.url)
    const path = url.pathname.slice('/api'.length)
    requests.push(url)
    const respond = () => {
      const today = '2026-12-06'
      const data = {
        '/reports/summary': { today, units: [{ ...stock, inbound: 1, outbound: 0 }] },
        '/reports/trend': [{ date: today, inbound: stock.quantity, outbound: 0 }],
        '/reports/products': [],
        '/stock/context': { today, locations: [{ ...stock }], historyProducts: [], historySlots: [] },
        '/stock/movements': { more: true, rows: [{ ...stock, type: 'IN', beforeQty: 0, afterQty: stock.quantity, createdAt: 0 }] },
        '/products': [], '/shelves': [],
        '/slots': Array.from({ length: 85 }, (_, i) => ({ ...stock, id: i + 1 })),
      }[path]
      assert.ok(data, path)
      request.success({ statusCode: 200, data })
    }
    if (held.has(path)) held.set(path, respond)
    else respond()
  })
  require('../app/utils/api').setWarehouse(2)
})

test('returning to home keeps the overview, movements and selected chart visible through both requests', async () => {
  const home = loadPage('pages/home/index')
  await home.load()
  home.selectBar({ currentTarget: { dataset: { index: 0 } } })
  held.set('/reports/summary', null)
  held.set('/reports/trend', null)
  stock.quantity = 8
  const refresh = home.load()
  await tick()
  assert.equal(home.data.loading, false)
  assert.equal(home.data.overview.stock.value, 5)
  assert.equal(home.data.recent.length, 1)
  held.get('/reports/summary')()
  await tick()
  assert.equal(home.data.reportLoading, false)
  assert.equal(home.data.report.inbound, '5 斤')
  held.get('/reports/trend')()
  await refresh
  assert.equal(home.data.overview.stock.value, 8)
  assert.equal(home.data.report.inbound, '8 斤')
  assert.equal(home.data.selectedBar, 0)
})

test('a role change clears administrator data before waiting for personal records', async () => {
  const home = loadPage('pages/home/index')
  await home.load()
  app.user.role = 'OPERATOR'
  held.set('/stock/context', null)
  const refresh = home.load()
  await tick()
  assert.equal(home.data.overview, null)
  assert.equal(home.data.report, null)
  assert.deepEqual(home.data.recent, [])
  held.get('/stock/context')()
  await refresh
  assert.equal(home.data.admin, false)
})

test('inventory refresh keeps loaded pages, expansion and native scroll position while updating balances', async () => {
  const page = loadPage('pages/inventory/index')
  await page.load()
  page.more()
  page.expand({ currentTarget: { dataset: { id: 67 } } })
  page.scrolled({ detail: { scrollTop: 2700 } })
  const writes = []
  const setData = page.setData.bind(page)
  page.setData = (patch, done) => { writes.push(patch); setData(patch, done) }
  held.set('/slots', null)
  const refresh = page.load()
  await tick()
  assert.equal(page.data.loading, false)
  assert.equal(page.data.shown[66].quantity, 5)
  stock.quantity = 9
  held.get('/slots')()
  await refresh
  assert.equal(page.data.shown[66].quantity, 9)
  assert.equal(page.data.expandedId, 67)
  assert.ok(writes.every(patch => !('scrollTop' in patch) && !patch.loading))
})

test('history keeps the current page visible through context and movement refresh', async () => {
  const page = loadPage('pages/history/index')
  await page.initialize()
  await page.load(2)
  app.historySlot = ''
  held.set('/stock/context', null)
  held.set('/stock/movements', null)
  const refresh = page.initialize()
  await tick()
  assert.equal(page.data.loading, false)
  held.get('/stock/context')()
  await tick()
  assert.equal(requests.at(-1).searchParams.get('page'), '2')
  assert.equal(page.data.loading, false)
  assert.equal(page.data.rows[0].quantity, 5)
  stock.quantity = 11
  held.get('/stock/movements')()
  await refresh
  assert.equal(page.data.page, 2)
  assert.equal(page.data.rows[0].quantity, 11)
})

test('operations keep quick choices and drafts, revalidate stock and discard drafts if a slot is rebound', async () => {
  const page = loadPage('pages/operations/index')
  await page.load()
  held.set('/stock/context', null)
  const refresh = page.load()
  await tick()
  assert.equal(page.data.loading, false)
  assert.equal(page.data.quick.length, 1)
  page.select(page.data.quick[0])
  page.setData({ mode: 'OUT', quantity: '4', pieceCount: '2', note: '保留备注' })
  let notice
  wx.showToast = options => { notice = options.title }
  await page.submit()
  assert.match(notice, /更新库存/)
  stock.quantity = 3
  held.get('/stock/context')()
  await refresh
  assert.equal(page.data.note, '保留备注')
  assert.equal(page.data.quantity, '4')
  assert.match(page.data.validation, /超过当前库存/)
  held.clear()
  stock.productId = 6
  await page.load()
  assert.equal(page.data.selected, null)
  assert.equal(page.data.quantity, '')
  assert.equal(page.data.note, '')
})

test('a workbench shortcut switches mode immediately and keeps input made during the refresh', async () => {
  const page = loadPage('pages/operations/index')
  await page.load()
  page.select(page.data.quick[0])
  page.setData({ quantity: '1', note: '旧备注' })
  app.operation = { mode: 'OUT' }
  held.set('/stock/context', null)
  const refresh = page.load()
  await tick()
  assert.equal(page.data.loading, false)
  assert.equal(page.data.mode, 'OUT')
  assert.equal(page.data.selected, null)
  assert.equal(page.data.note, '')
  page.select(page.data.quick[0])
  page.setData({ quantity: '2', pieceCount: '3' })
  held.get('/stock/context')()
  await refresh
  assert.equal(page.data.selected.id, stock.id)
  assert.equal(page.data.quantity, '2')
  assert.equal(page.data.preview, '3 斤')
})

test('an invalid QR entry leaves the freshly loaded manual choices available', async () => {
  const page = loadPage('pages/operations/index')
  app.operation = { token: 'invalid', mode: 'IN' }
  await page.load()
  assert.ok(page.data.error)
  assert.equal(page.data.selected, null)
  assert.equal(page.data.quick[0].id, stock.id)
})

test('switching warehouses removes the previous inventory before the new response arrives', async () => {
  const page = loadPage('pages/inventory/index')
  await page.load()
  app.warehouse = { id: 3, type: 'FISH_MAW' }
  require('../app/utils/api').setWarehouse(3)
  stock.warehouseId = 3
  held.set('/slots', null)
  const refresh = page.load()
  await tick()
  assert.equal(page.data.loading, true)
  assert.deepEqual(page.data.shown, [])
  held.get('/slots')()
  await refresh
  assert.equal(page.data.shown[0].warehouseId, 3)
})
