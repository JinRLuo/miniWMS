const { decimal, weightParts, weightText } = require('./model')

function reportRange(today, days) {
  const start = new Date(today + 'T00:00:00Z')
  start.setUTCDate(start.getUTCDate() - days + 1)
  return { from: start.toISOString().slice(0, 10), to: today }
}

function stockOverview(total, preference) {
  return {
    stock: weightParts(total.quantity, preference, total.unit),
    inbound: weightText(total.inbound, preference, total.unit),
    outbound: weightText(total.outbound, preference, total.unit),
  }
}

function totals(rows) {
  let inbound = 0
  let outbound = 0
  for (const row of rows) {
    inbound += Number(row.inbound)
    outbound += Number(row.outbound)
  }
  return { inbound: decimal(inbound), outbound: decimal(outbound) }
}

function warehouseReport(series, products, days, unit, preference) {
  const format = value => weightText(value, preference, unit)
  const total = totals(series)
  const net = decimal(total.inbound - total.outbound)
  const buckets = []
  const step = days === 30 ? 5 : 1
  for (let i = 0; i < series.length; i += step) {
    const rows = series.slice(i, i + step)
    const first = rows[0].date.slice(5)
    const last = rows[rows.length - 1].date.slice(5)
    buckets.push({ date: first, range: first === last ? first : first + ' 至 ' + last, ...totals(rows) })
  }
  const peak = Math.max(0, ...buckets.map(row => Math.max(row.inbound, row.outbound)))
  const height = value => value > 0 ? Math.max(2, 100 * value / peak) : 0
  const ranked = products.filter(row => row.unit === unit && row.outbound > 0)
    .sort((a, b) => b.outbound - a.outbound).slice(0, 5)
  return {
    inbound: format(total.inbound), outbound: format(total.outbound),
    net: (net > 0 ? '+' : '') + format(net),
    active: peak > 0,
    bars: buckets.map(row => ({
      date: row.date, range: row.range, inbound: format(row.inbound), outbound: format(row.outbound),
      inHeight: height(row.inbound), outHeight: height(row.outbound),
    })),
    ranked: ranked.map(row => ({
      id: row.id, name: row.name, outbound: format(row.outbound), stock: format(row.quantity),
      shareOfTop: 100 * row.outbound / ranked[0].outbound,
    })),
  }
}

module.exports = { reportRange, stockOverview, warehouseReport }
