const { test } = require('node:test')
const assert = require('node:assert/strict')
const { quantityInput, weight, weightText, inputWeight, scanToken, entryToken, requestId, movement, historyRange } = require('../app/utils/model')

test('default history range spans 7 days ago through today across month, year and leap-day boundaries', () => {
  assert.deepEqual(historyRange('2026-11-28'), { from: '2026-11-21', to: '2026-11-28' })
  assert.deepEqual(historyRange('2027-01-01'), { from: '2026-12-25', to: '2027-01-01' })
  assert.deepEqual(historyRange('2026-03-01'), { from: '2026-02-22', to: '2026-03-01' })
  assert.deepEqual(historyRange('2024-03-01'), { from: '2024-02-23', to: '2024-03-01' })
})

test('weights convert grams to exact thousandths of a jin', () => {
  assert.equal(quantityInput('0.001', 'JIN'), 0.001)
  assert.equal(quantityInput('0.5', 'GRAM'), 0.001)
  assert.equal(quantityInput('1500.5', 'GRAM'), 3.001)
  assert.equal(quantityInput('1.0100', 'JIN'), 1.01)
  assert.equal(weight(3.001, 'GRAM'), '1.5005')
  for (const value of ['0', '-1', '1e2', 'Infinity', '', '0.0001', '0.000000000001', '1.0000000001', '2147483648']) assert.throws(() => quantityInput(value, 'JIN'))
  for (const value of ['0.1', '0.6', '1.25', '0.50000001']) assert.throws(() => quantityInput(value, 'GRAM'), /0.5 克/)
})
test('existing QR labels and encoded mini program entry resolve only a token', () => {
  const token = 'a1234567-1234-4234-8234-123456789abc'
  assert.equal(scanToken(token.toUpperCase()), token)
  assert.equal(scanToken('https://wms.piuiq.com/m/slot/' + token + '?warehouse=2'), token)
  assert.equal(entryToken({ query: { q: encodeURIComponent('https://wms.piuiq.com/m/slot/' + token) } }), token)
  assert.equal(entryToken({ query: { scene: encodeURIComponent(token) } }), token)
  assert.equal(scanToken('pages/operations/index?token=' + token), token)
  assert.equal(entryToken({ query: {} }), '')
  for (const raw of ['https://example.com', token + 'bad', 'wrong-' + token, '%xx']) assert.throws(() => scanToken(raw))
})
test('request IDs are UUIDs and movement views preserve direction and units', () => {
  assert.match(requestId(), /^[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$/)
  const row = movement({ type: 'OUT', createdAt: 0, quantity: 0.001, beforeQty: 1, afterQty: 0.999, unit: '斤' }, 'GRAM')
  assert.equal(row.amount, '−0.5 g')
  assert.equal(row.balance, '500 g → 499.5 g')
  assert.equal(row.label, '出库')
})
test('metric displays switch at 1000g without losing half a gram or changing counted units', () => {
  for (const [base, expected] of [[0, '0 g'], [0.001, '0.5 g'], [1.999, '999.5 g'], [2, '1 kg'], [2.001, '1.0005 kg'], [3.001, '1.5005 kg'], [-2.001, '-1.0005 kg']])
    assert.equal(weightText(base, 'GRAM'), expected)
  assert.equal(weightText(1001, 'GRAM', '盒'), '1001 盒')
  assert.equal(weightText(3.001, 'JIN'), '3.001 斤')
  assert.equal(movement({ type: 'OUT', quantity: 0.001, beforeQty: 2, afterQty: 1.999, unit: '斤' }, 'GRAM').balance, '1 kg → 999.5 g')
})
test('kilogram inputs and unit switches preserve exact base quantities and half-gram precision', () => {
  assert.equal(quantityInput('1.5005', 'GRAM', true, 'KILOGRAM'), 3.001)
  assert.equal(quantityInput('0.0005', 'GRAM', true, 'KILOGRAM'), 0.001)
  for (const raw of ['0.0001', '1.0001', '1.00000001', '0.00050001'])
    assert.throws(() => quantityInput(raw, 'GRAM', true, 'KILOGRAM'), /0.5 克/)
  for (const base of [0.001, 1.999, 2, 2.001, 3.001]) {
    assert.equal(quantityInput(String(inputWeight(base, 'GRAM')), 'GRAM'), base)
    assert.equal(quantityInput(String(inputWeight(base, 'KILOGRAM')), 'GRAM', true, 'KILOGRAM'), base)
  }
})

test('slot and movement counts come only from recorded values and never from weight or decimal heads', () => {
  const { slotView, pieceInput } = require('../app/utils/model')
  assert.equal(slotView({ quantity: 5, headCount: 33.125, pieceCount: 143 }, 'JIN').pieces, '143 个')
  assert.equal(slotView({ quantity: 5, headCount: 33.125, pieceCount: null }, 'JIN').pieces, '个数待盘点')
  assert.equal(pieceInput('143'), 143)
  const row = movement({ type: 'OUT', quantity: 1, beforeQty: 5, afterQty: 4, headCount: 33.125, pieceCount: 17, beforePieces: 143, afterPieces: 126 }, 'JIN')
  assert.equal(row.pieces, '17 个')
  assert.equal(row.pieceBalance, '143 个 → 126 个')
  assert.equal(movement({ type: 'IN', headCount: 33.125 }, 'JIN').pieces, '历史未记录个数')
})
