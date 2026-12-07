const { test } = require('node:test')
const assert = require('node:assert/strict')
const { fresh, mockWx, loadPage } = require('./helpers')
const { reportRange, stockOverview, warehouseReport } = require('../app/utils/reports')

test('ranges include the warehouse date across year boundaries and leap days', () => {
  assert.deepEqual(reportRange('2027-01-03', 7), { from: '2026-12-28', to: '2027-01-03' })
  assert.deepEqual(reportRange('2024-03-01', 30), { from: '2024-02-01', to: '2024-03-01' })
})

test('fish reports sum in base units before formatting small and negative weights', () => {
  assert.deepEqual(stockOverview({ unit: '斤', quantity: 3, inbound: 0.001, outbound: 0 }, 'GRAM'),
    { stock: { value: 1.5, unit: 'kg' }, inbound: '0.5 g', outbound: '0 g' })
  const report = warehouseReport([
    { date: '2026-12-01', inbound: 0.1, outbound: 2.301 },
    { date: '2026-12-02', inbound: 0.2, outbound: 0 },
  ], [], 7, '斤', 'GRAM')
  assert.equal(report.inbound, '150 g')
  assert.equal(report.net, '-1.0005 kg')
  assert.equal(report.bars[0].outHeight, 100)
  assert.equal(report.bars[1].outHeight, 0)
  assert.equal(warehouseReport([], [], 7, '斤', 'GRAM').active, false)
})

test('30 days use six complete groups and rank only outgoing products of the same unit', () => {
  const series = Array.from({ length: 30 }, (_, i) => ({
    date: '2026-11-' + String(i + 1).padStart(2, '0'), inbound: 2, outbound: i === 29 ? 21 : 0,
  }))
  const products = Array.from({ length: 7 }, (_, id) => ({ id, unit: '件', quantity: 9, outbound: id }))
  products.push({ id: 7, unit: '包', outbound: 200 })
  const report = warehouseReport(series, products, 30, '件', 'JIN')
  assert.equal(report.bars.length, 6)
  assert.equal(report.bars[5].range, '11-26 至 11-30')
  assert.equal(report.bars[5].inbound, '10 件')
  assert.equal(report.bars[5].outbound, '21 件')
  assert.equal(report.net, '+39 件')
  assert.deepEqual(report.ranked.map(row => row.id), [6, 5, 4, 3, 2])
  assert.equal(report.ranked[0].stock, '9 件')
  assert.equal(report.ranked[0].shareOfTop, 100)
})

test('dashboard keeps the selected unit and period when requests race or a report needs retry', async () => {
  fresh()
  const trends = []
  const respond = (request, data) => request.success({ statusCode: 200, data })
  mockWx(request => {
    const url = new URL(request.url)
    assert.equal(url.searchParams.get('warehouseId'), '1')
    if (url.pathname.endsWith('/summary')) respond(request, {
      today: '2027-01-03', zone: 'Asia/Shanghai', products: 2, occupiedSlots: 1, slots: 3, lowStock: 1,
      units: [{ unit: '件', quantity: 4, inbound: 0, outbound: 0 }, { unit: '包', quantity: 9, inbound: 3, outbound: 0 }],
    })
    else if (url.pathname.endsWith('/movements')) respond(request, { rows: [] })
    else if (url.pathname.endsWith('/products')) respond(request, [])
    else if (url.pathname.endsWith('/trend')) {
      trends.push({ request, params: url.searchParams })
      if (trends.length === 1) respond(request, [])
    } else assert.fail(url.pathname)
  })
  require('../app/utils/api').setWarehouse(1)
  const app = { ready: async () => {}, user: { role: 'ADMIN' }, warehouse: { id: 1, type: 'GENERAL' } }
  global.getApp = () => app
  const home = loadPage('pages/home/index')
  await home.load()
  assert.equal(trends[0].params.get('from'), '2026-12-28')
  const old = home.changeDays({ currentTarget: { dataset: { days: 30 } } })
  const latest = home.changeUnit({ detail: { value: '1' } })
  assert.equal(trends[2].params.get('from'), '2026-12-05')
  assert.equal(trends[2].params.get('to'), '2027-01-03')
  assert.equal(trends[2].params.get('unit'), '包')
  respond(trends[2].request, [{ date: '2026-12-05', inbound: 3, outbound: 1 }])
  await latest
  trends[1].request.fail()
  await old
  assert.equal(home.data.reportError, '')
  assert.equal(home.data.report.net, '+2 包')
  home.selectBar({ currentTarget: { dataset: { index: 0 } } })
  assert.equal(home.data.selectedBar, 0)
  const failed = home.changeDays({ currentTarget: { dataset: { days: 7 } } })
  trends[3].request.fail()
  await failed
  assert.ok(home.data.reportError)
  assert.equal(home.data.report, null)
  assert.equal(home.data.selectedBar, -1)
  assert.equal(home.data.overview.inbound, '3 包')
  const retry = home.loadReport()
  respond(trends[4].request, [])
  await retry
  assert.equal(home.data.reportError, '')
  assert.equal(home.data.report.active, false)
})

test('unified dashboardOutbound ranks mixed weight and count products together and formats converted weight', () => {
  const { convertedWeightText } = require('../app/utils/model')
  const report = warehouseReport(
    [{ date: '2026-12-01', inbound: 14, outbound: 6 }],
    [
      { id: 1, name: '新疆红枣', unit: '斤', measureType: 'WEIGHT', quantity: 5, outbound: 2, dashboardQuantity: 5, dashboardOutbound: 2 },
      { id: 2, name: '生抽', unit: '瓶', measureType: 'COUNT', unitWeight: 1, quantity: 10, outbound: 4, dashboardQuantity: 10, dashboardOutbound: 4 },
    ],
    7, '斤', 'GRAM',
  )
  assert.deepEqual(report.ranked.map(row => row.id), [2, 1])
  assert.equal(report.ranked[0].outbound, '2 kg')
  assert.equal(report.ranked[0].stock, '5 kg')
  assert.equal(report.ranked[1].outbound, '1 kg')
  assert.equal(convertedWeightText(10, { measureType: 'COUNT', unit: '瓶', unitWeight: 1 }, 'GRAM'), '合 5 kg')
  assert.equal(convertedWeightText(5, { measureType: 'WEIGHT', unit: '斤', unitWeight: 1 }, 'GRAM'), '')
})
