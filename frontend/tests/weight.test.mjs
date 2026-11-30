import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import ts from 'typescript'

const source = readFileSync(new URL('../src/weight-values.ts', import.meta.url), 'utf8')
const { outputText } = ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 } })
const { weightParts, parseWeightInput, toInputWeight } = await import('data:text/javascript;base64,' + Buffer.from(outputText).toString('base64'))

test('metric display selects g or kg at the boundary and preserves 0.5g precision', () => {
  for (const [base, value, unit] of [[0, 0, 'g'], [0.001, 0.5, 'g'], [1.999, 999.5, 'g'], [2, 1, 'kg'], [2.001, 1.0005, 'kg'], [-2.001, -1.0005, 'kg']])
    assert.deepEqual(weightParts(base, 'GRAM'), { value, unit })
  assert.deepEqual(weightParts(1001, 'GRAM', '件'), { value: 1001, unit: '件' })
  assert.deepEqual(weightParts(3.001, 'JIN'), { value: 3.001, unit: '斤' })
})
test('all input units round-trip the same physical weight without precision loss', () => {
  for (const base of [0.001, 1.999, 2, 2.001, 3.001])
    for (const unit of ['JIN', 'GRAM', 'KILOGRAM']) assert.equal(parseWeightInput(String(toInputWeight(base, unit)), unit), base)
  assert.equal(parseWeightInput('0', 'GRAM', true), 0)
  assert.equal(parseWeightInput('1.500500', 'KILOGRAM'), 3.001)
})
test('invalid precision, negative, nonfinite and overflow values cannot be submitted', () => {
  for (const raw of ['', '0', '-1', 'Infinity', '1e2', '2147483648']) assert.throws(() => parseWeightInput(raw, 'JIN'))
  for (const raw of ['0.1', '0.6', '1.25', '0.50000001']) assert.throws(() => parseWeightInput(raw, 'GRAM'))
  for (const raw of ['0.0001', '1.0001', '1.00000001', '0.00050001']) assert.throws(() => parseWeightInput(raw, 'KILOGRAM'))
})
