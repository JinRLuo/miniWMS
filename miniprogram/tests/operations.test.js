const { test, beforeEach } = require('node:test')
const assert = require('node:assert/strict')
const { fresh, mockWx, loadPage } = require('./helpers')
let app
const slot = { id: 5, productId: 7, code: 'YJ01-01-01', quantity: 5, pieceCount: 160, active: true, productActive: true,
  warehouseId: 2, unit: '斤', variety: '白花', headCount: 33, productName: '白花 · 33头' }
beforeEach(() => {
  fresh(); mockWx()
  app = { user: { id: 3, role: 'OPERATOR' }, warehouse: { id: 2, type: 'FISH_MAW' }, preferences: { weightUnit: 'JIN' },
    ready: async () => {}, operation: null }
  global.getApp = () => app
})
const event = (field, value) => ({ currentTarget: { dataset: { field } }, detail: { value } })
async function setup(selectedSlot = slot) {
  require('../app/utils/api').setWarehouse(app.warehouse.id)
  wx.request = options => {
    if (options.url.includes('/stock/context')) options.success({ statusCode: 200, data: { locations: [selectedSlot] } })
    else if (options.url.includes('/auth/csrf')) options.success({ statusCode: 200, data: { token: 'csrf' } })
    else throw new Error('Unexpected request: ' + options.url)
  }
  const page = loadPage('pages/operations/index.js')
  await page.load(); page.select(selectedSlot)
  page.input(event('quantity', '1.125'))
  if (app.warehouse.type === 'FISH_MAW') page.input(event('pieceCount', '32'))
  return page
}
test('quick choices follow the operation and search, then open the exact slot without submitting', async () => {
  require('../app/utils/api').setWarehouse(2)
  const locations = Array.from({ length: 9 }, (_, id) => ({ ...slot, id, code: 'G-' + id }))
  locations[0].quantity = 0
  locations[1].productActive = false
  locations[2].active = false
  wx.request = options => {
    assert.match(options.url, /stock\/context/)
    options.success({ statusCode: 200, data: { locations } })
  }
  let scrollTop
  wx.pageScrollTo = options => { scrollTop = options.scrollTop }
  app.operation = { mode: 'OUT' }
  const page = loadPage('pages/operations/index')
  await page.load()
  assert.deepEqual(page.data.quick.map(row => row.id), [1, 3, 4, 5, 6, 7])
  assert.equal(page.data.options.length, 9)
  page.mode({ currentTarget: { dataset: { mode: 'IN' } } })
  assert.deepEqual(page.data.quick.map(row => row.id), [0, 3, 4, 5, 6, 7])
  page.input(event('query', 'g-8'))
  assert.deepEqual(page.data.quick.map(row => row.id), [8])
  const tap = { currentTarget: { dataset: { id: '8' } } }
  page.data.locating = true
  page.pickQuick(tap)
  assert.equal(page.data.selected, null)
  page.data.locating = false
  page.pickQuick(tap)
  assert.equal(page.data.selected.code, 'G-8')
  assert.equal(page.data.quantity, '')
  assert.equal(scrollTop, 0)
})
test('network loss persists a request and retries exactly the same payload after page recreation', async () => {
  const page = await setup()
  page.toggleNote()
  assert.equal(page.data.noteExpanded, true)
  page.input(event('note', ' 实际验收备注 '))
  page.toggleNote()
  assert.equal(page.data.noteExpanded, false)
  const api = require('../app/utils/api')
  api.setWarehouse(2)
  const original = wx.request
  let first
  wx.request = options => {
    if (options.url.includes('/stock/in?')) { first = structuredClone(options.data); options.fail({ errMsg: 'timeout' }) }
    else original(options)
  }
  await page.submit()
  assert.equal(first.quantity, 1.125)
  assert.equal(first.pieceCount, 32)
  assert.equal(first.note, '实际验收备注')
  assert.ok(page.data.pending)
  const saved = require('../app/utils/pending').read(3)
  assert.deepEqual(saved.body, first)
  page.input(event('quantity', '9'))
  assert.equal(page.data.quantity, '1.125')
  page.mode({ currentTarget: { dataset: { mode: 'OUT' } } })
  assert.equal(page.data.mode, 'IN')
  delete require.cache[require.resolve('../app/pages/operations/index')]
  const recreated = loadPage('pages/operations/index.js')
  await recreated.load()
  assert.deepEqual(recreated.data.pending.body, first)
  wx.request = options => {
    assert.deepEqual(options.data, first)
    options.success({ statusCode: 200, data: { documentNo: 'IN-test', changes: [{ afterQty: 6.125, afterPieces: 192 }] } })
  }
  await recreated.send()
  assert.equal(recreated.data.result.amount, '6.125 斤')
  assert.equal(recreated.data.pending, null)
  assert.equal(require('../app/utils/pending').read(3), null)
  assert.equal(recreated.data.quantity, '')
  assert.equal(recreated.data.pieceCount, '')
  assert.equal(recreated.data.selected.pieceCount, 192)
  assert.equal(recreated.data.result.pieces, '192 个')
})
test('pending requests stay isolated between accounts', async () => {
  const store = require('../app/utils/pending')
  store.save(3, { requestId: 'request-a' })
  assert.equal(store.read(4), null)
  assert.deepEqual(store.read(3), { requestId: 'request-a' })
})
test('switching mode clears weight and validation rejects overdraw, inactive and unbound cells', async () => {
  const page = await setup()
  page.mode({ currentTarget: { dataset: { mode: 'OUT' } } })
  assert.equal(page.data.quantity, '')
  page.input(event('quantity', '6'))
  assert.throws(() => page.validate(), /不能超过/)
  page.setData({ selected: Object.assign({}, slot, { active: false }) })
  assert.throws(() => page.validate(), /已停用/)
  page.setData({ selected: Object.assign({}, slot, { productId: null }) })
  assert.throws(() => page.validate(), /尚未绑定/)
})
test('storage failure prevents sending a new stock operation', async () => {
  const page = await setup()
  let sent = false
  wx.setStorageSync = () => { throw new Error('存储空间不足') }
  wx.request = () => { sent = true }
  await page.submit()
  assert.equal(sent, false)
  assert.match(page.data.error, /存储空间不足/)
})
test('gram input sends jin quantity and a different warehouse cannot be selected directly', async () => {
  const page = await setup()
  page._preference = 'GRAM'
  page.input(event('quantity', '0.5'))
  assert.equal(page.validate(), 0.001)
  assert.throws(() => page.select(Object.assign({}, slot, { warehouseId: 1 })), /切换仓库/)
})
test('metric input defaults to grams and switching to kilograms preserves the submitted physical weight', async () => {
  app.preferences.weightUnit = 'GRAM'
  const page = await setup()
  assert.equal(page.data.inputUnit, 'GRAM')
  assert.equal(page.data.unit, 'g')
  page.input(event('quantity', '1500.5'))
  assert.equal(page.validate(), 3.001)
  assert.equal(page.data.selected.amount, '2.5 kg')
  assert.equal(page.data.preview, '4.0005 kg')
  const toggle = unit => ({ currentTarget: { dataset: { unit } } })
  page.changeInputUnit(toggle('KILOGRAM'))
  assert.equal(page.data.quantity, '1.5005')
  assert.equal(page.data.unit, 'kg')
  assert.equal(page.validate(), 3.001)
  page.changeInputUnit(toggle('GRAM'))
  assert.equal(page.data.quantity, '1500.5')
  page.input(event('quantity', '0.6'))
  page.changeInputUnit(toggle('KILOGRAM'))
  assert.equal(page.data.inputUnit, 'GRAM')
  assert.match(page.data.validation, /0.5 克/)
  page.input(event('quantity', '500'))
  page.changeInputUnit(toggle('KILOGRAM'))
  page.setData({ pending: { body: { quantity: 1 } } })
  page.changeInputUnit(toggle('GRAM'))
  assert.equal(page.data.inputUnit, 'KILOGRAM')
})

test('snack operations preserve product units and reject fractional quantities with a gram preference', async () => {
  app.warehouse = { id: 1, type: 'GENERAL' }
  app.preferences.weightUnit = 'GRAM'
  const snack = { ...slot, warehouseId: 1, headCount: null, unit: '盒', productName: '零食礼盒' }
  const page = await setup(snack)
  page.input(event('quantity', '2'))
  assert.equal(page.data.unit, '盒')
  assert.equal(page.data.selected.amount, '5 盒')
  assert.equal(page.validate(), 2)
  assert.equal(page.data.preview, '7 盒')
  page.input(event('quantity', '0.5'))
  assert.throws(() => page.validate(), /整数/)
})

test('fish operations require actual integer pieces, reject piece overdraw and clear both fields on mode changes', async () => {
  const page = await setup()
  page.input(event('pieceCount', ''))
  assert.throws(() => page.validate(), /实际个数/)
  for (const raw of ['1.5', '0', '-1', '2147483648']) {
    page.input(event('pieceCount', raw))
    assert.throws(() => page.validate(), /整数/)
  }
  page.mode({ currentTarget: { dataset: { mode: 'OUT' } } })
  assert.equal(page.data.quantity, '')
  assert.equal(page.data.pieceCount, '')
  page.input(event('quantity', '1'))
  page.input(event('pieceCount', '161'))
  assert.throws(() => page.validate(), /超过当前个数/)
  page.input(event('pieceCount', '17'))
  assert.equal(page.validate(), 1)
  assert.equal(page.data.previewPieces, '143 个')
  page.setData({ selected: { ...slot, pieceCount: null } })
  assert.throws(() => page.validate(), /待盘点/)
})
