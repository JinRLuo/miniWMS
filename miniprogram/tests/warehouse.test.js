const { test, beforeEach } = require('node:test')
const assert = require('node:assert/strict')
const { fresh, mockWx, instance, loadPage } = require('./helpers')
const warehouses = [{ id: 1, name: '零食仓库', type: 'GENERAL' }, { id: 2, name: '鱼胶仓库', type: 'FISH_MAW' },
  { id: 9, name: '未来半成品仓库', type: 'GENERAL' }]
let app, routes, requests
beforeEach(async () => {
  fresh(); routes = []; requests = []
  mockWx(options => {
    const url = new URL(options.url); requests.push(url)
    let data
    if (url.pathname.endsWith('/warehouses')) data = warehouses
    else if (url.pathname.endsWith('/auth/preferences')) data = { weightUnit: 'GRAM' }
    else assert.fail('Unexpected request: ' + url.pathname)
    options.success({ statusCode: 200, data })
  })
  wx.reLaunch = options => routes.push(options.url)
  let definition; global.App = value => { definition = value }
  require('../app/app')
  app = instance(definition)
  app.user = { id: 5, role: 'ADMIN', approved: true }
  app.ready = async () => app.user
  global.getApp = () => app
  await app.loadSettings()
})

test('warehouse choices come from the server and remember any warehouse ID for the current account', async () => {
  assert.equal(app.warehouse.id, 2)
  assert.equal(app.warehouses.length, 3)
  app.operation = { slotId: 10 }; app.historySlot = 11
  app.switchWarehouse(1)
  assert.equal(routes.at(-1), '/pages/home/index')
  assert.equal(app.operation, null); assert.equal(app.historySlot, null)
  await app.loadSettings()
  assert.equal(app.warehouse.name, '零食仓库')
  app.switchWarehouse(9)
  app.warehouse = null
  await app.loadSettings()
  assert.equal(app.warehouse.id, 9)
  app.user = { ...app.user, id: 6 }; app.warehouse = null
  await app.loadSettings()
  assert.equal(app.warehouse.id, 2)
  assert.throws(() => app.selectWarehouse(404), /不可用/)
})

test('a pending stock request keeps its warehouse and prevents switching until confirmed', async () => {
  const pending = require('../app/utils/pending')
  pending.save(5, { warehouseId: 1 })
  assert.throws(() => app.switchWarehouse(9), /零食仓库.*确认/)
  await app.loadSettings()
  assert.equal(app.warehouse.id, 1)
  pending.clear(5)
  app._stockBusy = true
  assert.throws(() => app.switchWarehouse(2), /正在提交/)
  app._stockBusy = false
  app.switchWarehouse(2)
  assert.equal(app.warehouse.id, 2)
})

test('scanning an existing snack label selects its warehouse and keeps integer product units', async () => {
  const snack = { id: 3, warehouseId: 1, productId: 4, code: 'S01-1', unit: '盒', headCount: null,
    quantity: 12, active: true, productActive: true, productName: '饼干', sku: 'SNACK' }
  wx.request = options => {
    const url = new URL(options.url); requests.push(url)
    if (url.pathname.includes('/slots/resolve/')) options.success({ statusCode: 200, data: snack })
    else if (url.pathname.endsWith('/stock/context')) options.success({ statusCode: 200, data: { locations: [snack] } })
    else assert.fail('Unexpected request: ' + url.pathname)
  }
  const page = loadPage('pages/operations/index')
  await require('../app/utils/page').guard(page, 'operations')
  await page.resolve('11111111-1111-4111-8111-111111111111')
  assert.equal(app.warehouse.id, 1)
  assert.equal(page.data.fish, false)
  assert.equal(page.data.unit, '盒')
  assert.equal(page.data.selected.amount, '12 盒')
  assert.equal(requests.at(-1).searchParams.get('warehouseId'), '1')
  page.input({ currentTarget: { dataset: { field: 'quantity' } }, detail: { value: '3' } })
  assert.equal(page.validate(), 3)
  assert.equal(page.data.preview, '15 盒')
})

test('WeChat launch, in-app path, opaque URL and legacy labels all select the same slot', async () => {
  const token = '11111111-1111-4111-8111-111111111111'
  const link = 'https://mp.weixin.qq.com/a/AbC-123'
  const snack = { id: 9, warehouseId: 1, productId: 4, code: 'S01-1', unit: '盒', quantity: 12,
    active: true, productActive: true, productName: '饼干', sku: 'SNACK' }
  const lookups = []
  wx.request = options => {
    const url = new URL(options.url)
    assert.equal(url.origin, new URL(require('../app/config').baseUrl).origin)
    let data
    if (url.pathname === '/api/branding') data = { name: '小满库存助手', logoUrl: null }
    else if (url.pathname.endsWith('/auth/csrf')) data = { token: 'csrf' }
    else if (url.pathname.endsWith('/stock/context')) data = { locations: url.searchParams.get('warehouseId') === '1' ? [snack] : [] }
    else if (url.pathname.includes('/slots/resolve/')) {
      lookups.push([options.method, url.pathname, options.data])
      data = snack
    } else assert.fail('Unexpected request: ' + url.pathname)
    options.success({ statusCode: 200, data })
  }
  wx.switchTab = options => routes.push(options.url)
  const path = 'pages/operations/index'
  app.onShow({ path, query: { token, q: link } })
  assert.equal(routes.at(-1), '/' + path)
  const page = loadPage(path)
  await page.load()
  assert.equal(app.warehouse.id, 1)
  assert.equal(page.data.selected.id, snack.id)
  assert.equal(app.operation, null)
  assert.equal(page.data.mode, 'IN')
  assert.deepEqual(lookups.pop(), ['GET', '/api/slots/resolve/' + token, undefined])

  page.data.mode = 'OUT'
  for (const value of [
    { result: link, path: path + '?token=' + token },
    { path: encodeURIComponent(path + '?token=' + token) },
    { path: 'pages/other/index', result: 'https://warehouse.example/m/slot/' + token },
    { result: token },
    { result: link },
  ]) {
    page.data.selected = null
    wx.scanCode = options => options.success(value)
    await page.scan()
    assert.equal(page.data.error, '')
    assert.equal(page.data.selected.id, snack.id)
    assert.equal(page.data.mode, 'OUT')
    assert.deepEqual(lookups.pop(), value.result === link && !value.path
      ? ['POST', '/api/slots/resolve/wechat', { code: link }]
      : ['GET', '/api/slots/resolve/' + token, undefined])
  }
  wx.scanCode = options => options.success({ result: 'https://mp.weixin.qq.com.example.org/AbC-123' })
  await page.scan()
  assert.match(page.data.error, /未识别/)
  assert.equal(lookups.length, 0)
})

test('snack history uses product selection and clears another warehouse filters', async () => {
  wx.request = options => {
    const url = new URL(options.url); requests.push(url)
    let data
    if (url.pathname.endsWith('/stock/context')) data = { historyProducts: [{ id: 4, sku: 'S1', name: '饼干', active: true }],
      historySlots: [], historyOperators: [], zone: 'Asia/Shanghai', today: '2026-11-29' }
    else if (url.pathname.endsWith('/stock/movements')) data = { rows: [], more: false }
    else assert.fail('Unexpected request: ' + url.pathname)
    options.success({ statusCode: 200, data })
  }
  const page = loadPage('pages/history/index')
  await page.initialize()
  page.data.form = { ...page.data.form, variety: '白花', headCount: 33, slotId: 999 }
  app.selectWarehouse(1)
  await page.initialize()
  assert.equal(page.data.fish, false)
  assert.equal(page.data.form.variety, '')
  assert.equal(page.data.form.slotId, '')
  page.product({ detail: { value: '1' } })
  await page.apply()
  assert.equal(requests.at(-1).searchParams.get('productId'), '4')
  assert.equal(requests.at(-1).searchParams.get('warehouseId'), '1')
  assert.ok(!requests.at(-1).searchParams.has('headCount'))
})

test('an approved account without warehouse grants can view the demo and request warehouse access', async () => {
  wx.request = options => {
    const path = new URL(options.url).pathname
    let data
    if (path.endsWith('/warehouses')) data = []
    else if (path.endsWith('/auth/preferences')) data = { weightUnit: 'GRAM' }
    else if (path.endsWith('/auth/wechat/demo-warehouse')) data = {
      warehouse: { id: 9001, name: '零食演示仓库' }, products: [], shelves: [], slots: [],
    }
    else assert.fail('Unexpected request: ' + path)
    options.success({ statusCode: 200, data })
  }
  await app.loadSettings()
  assert.deepEqual(app.warehouses, [])
  assert.equal(app.warehouse, null)
  assert.equal(app.user.approved, true)
  assert.equal(app.destination(), '/pages/pending/index')
  app.refreshAccess = async () => app.user
  const page = loadPage('pages/pending/index')
  await page.refresh()
  assert.equal(page.data.accountId, 5)
  assert.equal(page.data.demo.name, '零食演示仓库')
  assert.deepEqual(routes, [])
})

test('revoked warehouse selections fall back to an authorized warehouse and cannot be selected again', async () => {
  app.selectWarehouse(9)
  wx.request = options => {
    const path = new URL(options.url).pathname
    const data = path.endsWith('/warehouses') ? [warehouses[0]] : { weightUnit: 'JIN' }
    options.success({ statusCode: 200, data })
  }
  await app.loadSettings()
  assert.deepEqual(app.warehouses.map(item => item.id), [1])
  assert.equal(app.warehouse.id, 1)
  assert.throws(() => app.selectWarehouse(9), /不可用/)
})

test('custom floor-stack dry goods warehouse supports both weight (metric/jin) and count items without fish pieces', async () => {
  const dryWarehouse = { id: 3, name: '干货仓库', type: 'GENERAL', defaultStorageType: 'FLOOR_STACK', active: true }
  app.warehouses = [...warehouses, dryWarehouse]
  app.selectWarehouse(3)
  app.preferences = { weightUnit: 'GRAM' }
  const weightSlot = { id: 30, warehouseId: 3, productId: 40, code: 'D01-01', storageType: 'FLOOR_STACK',
    unit: '斤', measureType: 'WEIGHT', headCount: null, pieceCount: null, quantity: 2, unitPrice: 28.5,
    active: true, productActive: true, productName: '新疆红枣', sku: 'GH-001' }
  const countSlot = { id: 31, warehouseId: 3, productId: 41, code: 'S01-1', storageType: 'SHELF_LAYER',
    unit: '瓶', measureType: 'COUNT', headCount: null, pieceCount: null, quantity: 12, unitPrice: 15,
    active: true, productActive: true, productName: '酱油', sku: 'GH-002' }
  wx.request = options => {
    const url = new URL(options.url)
    if (url.pathname.endsWith('/stock/context')) options.success({ statusCode: 200, data: { locations: [weightSlot, countSlot] } })
    else assert.fail('Unexpected request: ' + url.pathname)
  }
  const page = loadPage('pages/operations/index')
  await page.load()
  assert.equal(page.data.slotLabel, '地堆位')
  assert.equal(page.data.fish, false)

  // Select weight slot in dry goods warehouse: metric unit toggle works, decimal allowed, no pieceCount required
  page.select(weightSlot)
  assert.equal(page.data.isWeight, true)
  assert.equal(page.data.metric, true)
  assert.equal(page.data.unit, 'g')
  assert.equal(page.data.selected.amount, '1 kg')
  assert.equal(page.data.selected.unitPriceLabel, '28.50 元/500g')
  page.input({ currentTarget: { dataset: { field: 'quantity' } }, detail: { value: '500' } })
  assert.equal(page.validate(), 1)
  assert.equal(page.data.preview, '1.5 kg')
  page.changeInputUnit({ currentTarget: { dataset: { unit: 'KILOGRAM' } } })
  assert.equal(page.data.unit, 'kg')
  assert.equal(page.data.quantity, '0.5')

  // Select count slot in the same warehouse: integer only, unitPrice shows 元/瓶
  page.select(countSlot)
  assert.equal(page.data.isWeight, false)
  assert.equal(page.data.metric, false)
  assert.equal(page.data.unit, '瓶')
  assert.equal(page.data.selected.amount, '12 瓶')
  assert.equal(page.data.selected.unitPriceLabel, '15.00 元/瓶')
  page.input({ currentTarget: { dataset: { field: 'quantity' } }, detail: { value: '1.5' } })
  assert.throws(() => page.validate(), /整数/)
  page.input({ currentTarget: { dataset: { field: 'quantity' } }, detail: { value: '3' } })
  assert.equal(page.validate(), 3)
  assert.equal(page.data.preview, '15 瓶')
})
