const { getBranding } = require('./branding')
const labels = { IN: '入库', OUT: '出库', TRANSFER_IN: '移库转入', TRANSFER_OUT: '移库转出' }
const decimal = value => Math.round(Number(value) * 1000) / 1000
const inputFactor = unit => unit === 'GRAM' ? 500 : unit === 'KILOGRAM' ? 0.5 : 1
const inputWeight = (base, unit) => Number((Number(base) * inputFactor(unit)).toFixed(6))
function isWeightItem(item) {
  if (!item) return false
  if (item.measureType) return item.measureType === 'WEIGHT'
  return item.headCount != null || item.unit === '斤'
}
function weightParts(value, preference, unit = '斤', measureType = null) {
  if (measureType === 'COUNT' || preference !== 'GRAM' || unit !== '斤') return { value: Number(value), unit: unit || '' }
  const grams = Number((Number(value) * 500).toFixed(6))
  return Math.abs(grams) >= 1000 ? { value: Number((grams / 1000).toFixed(6)), unit: 'kg' } : { value: grams, unit: 'g' }
}
function unitPriceText(value, preference, unit = '斤', measureType = null) {
  if (value == null) return '未设置'
  const weight = measureType ? measureType === 'WEIGHT' : unit === '斤'
  return Number(value).toFixed(2) + (weight ? (preference === 'GRAM' ? ' 元/500g' : ' 元/斤') : ' 元/' + (unit || '件'))
}
const unitLabel = preference => preference === 'GRAM' ? '克/千克' : '斤'
const weight = (value, preference, unit = '斤', measureType = null) => String(weightParts(value, preference, unit, measureType).value)
function weightText(value, preference, unit = '斤', measureType = null) {
  const parts = weightParts(value, preference, unit, measureType)
  return parts.value + ' ' + parts.unit
}
function convertedWeightText(value, item, preference) {
  if (!item || isWeightItem(item) || item.unitWeight == null) return ''
  return '合 ' + weightText(decimal(Number(value) * Number(item.unitWeight)), preference, '斤', 'WEIGHT')
}
function quantityInput(raw, preference, isWeight = true, inputUnit = preference) {
  const value = String(raw).trim()
  if (!/^\d+(?:\.\d+)?$/.test(value)) throw new Error('请输入大于 0 的操作' + (isWeight ? '重量' : '数量'))
  const number = Number(value)
  if (!isWeight) {
    if (!Number.isSafeInteger(number) || number <= 0 || number > 2147483647) throw new Error('操作数量必须为大于 0 的整数，且不能超过库存上限')
    return number
  }
  const choice = preference === 'GRAM' && inputUnit === 'KILOGRAM' ? 'KILOGRAM' : preference
  const base = number / inputFactor(choice)
  if (!Number.isFinite(base) || base <= 0 || base > 2147483647) throw new Error('操作重量超出允许范围')
  const fraction = (value.split('.')[1] || '').replace(/0+$/, '')
  const valid = choice === 'GRAM' ? fraction === '' || fraction === '5'
    : choice === 'KILOGRAM' ? fraction.length <= 4 && Number(fraction.padEnd(4, '0')) % 5 === 0
      : fraction.length <= 3
  if (!valid) throw new Error(choice === 'JIN' ? '重量最多支持三位小数' : '重量最小精度为 0.5 克（0.0005 千克）')
  return decimal(base)
}
const pieceText = (value, unknown = '个数待盘点') => value == null ? unknown : value + ' 个'
function pieceInput(raw) {
  const value = String(raw).trim()
  const pieces = Number(value)
  if (!/^\d+$/.test(value) || !Number.isSafeInteger(pieces) || pieces <= 0 || pieces > 2147483647)
    throw new Error('请填写实际个数，须为1至2147483647的整数')
  return pieces
}
function requestId() {
  return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, c => {
    const r = Math.floor(Math.random() * 16)
    return (c === 'x' ? r : (r & 3) | 8).toString(16)
  })
}
function decode(raw) { try { return decodeURIComponent(raw) } catch (_) { return raw } }
function scanToken(raw) {
  const text = decode(String(raw || '').trim())
  const uuid = '[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}'
  const match = text.match(new RegExp('(?:^|/m/slot/|[?&](?:token|scene)=)(' + uuid + ')(?:$|[?#&])', 'i'))
  if (!match) throw new Error('未识别到「' + getBranding().name + '」库位二维码，请扫描仓库标签')
  return match[1].toLowerCase()
}
function scanTarget(result, path) {
  // WeChat can return both an opaque QR URL and the mini program path with the slot token.
  if (path) {
    try { return { token: scanToken(path) } } catch (_) { /* Try the original QR content. */ }
  }
  const code = String(result || '').trim()
  if (code.length <= 512 && /^https?:\/\/(?:[a-zA-Z0-9-]+\.)*weixin\.qq\.com\/[!-~]+$/.test(code)) return { code }
  return { token: scanToken(code) }
}
function entryToken(options) {
  const query = options && options.query || {}
  const raw = query.token || query.q || query.scene
  if (!raw) return ''
  return scanToken(raw)
}
function dateTime(value, zone = 'Asia/Shanghai') {
  try {
    return new Intl.DateTimeFormat('zh-CN', { timeZone: zone, year: 'numeric', month: '2-digit', day: '2-digit',
      hour: '2-digit', minute: '2-digit', hour12: false }).format(new Date(value))
  } catch (_) {
    // WeChat JSCore versions without Intl: explicitly show the Shanghai timezone.
    const date = new Date(Number(value) + 8 * 3600000)
    const pad = n => String(n).padStart(2, '0')
    return date.getUTCFullYear() + '/' + pad(date.getUTCMonth() + 1) + '/' + pad(date.getUTCDate()) + ' ' +
      pad(date.getUTCHours()) + ':' + pad(date.getUTCMinutes()) + '（上海）'
  }
}
function historyRange(today) {
  // Use the server's warehouse date, independent of the phone's timezone.
  const start = new Date(Date.parse(today + 'T00:00:00Z') - 7 * 86400000)
  return { from: start.toISOString().slice(0, 10), to: today }
}
function movement(row, preference, zone) {
  return Object.assign({}, row, { label: labels[row.type], time: dateTime(row.createdAt, zone),
    amount: (row.afterQty > row.beforeQty ? '+' : '−') + weightText(row.quantity, preference, row.unit, row.measureType),
    balance: weightText(row.beforeQty, preference, row.unit, row.measureType) + ' → ' + weightText(row.afterQty, preference, row.unit, row.measureType),
    pieces: row.headCount == null ? '' : pieceText(row.pieceCount, '历史未记录个数'),
    pieceBalance: row.headCount == null ? '' : pieceText(row.beforePieces, '未记录') + ' → ' + pieceText(row.afterPieces, '未记录'),
    inbound: row.afterQty > row.beforeQty })
}
function slotView(slot, preference) {
  return Object.assign({}, slot, {
    isWeight: isWeightItem(slot),
    amount: weightText(slot.quantity, preference, slot.unit, slot.measureType),
    convertedWeight: convertedWeightText(slot.quantity, slot, preference),
    label: slot.code + ' · ' + (slot.productName || '未绑定商品'),
    pieces: pieceText(slot.pieceCount),
    unitPriceLabel: unitPriceText(slot.unitPrice, preference, slot.unit, slot.measureType),
  })
}
module.exports = { isWeightItem, unitPriceText, pieceText, pieceInput, unitLabel, decimal, weight, weightParts, weightText, convertedWeightText, inputWeight, quantityInput, requestId, scanToken, scanTarget, entryToken, dateTime, historyRange, movement, slotView }
