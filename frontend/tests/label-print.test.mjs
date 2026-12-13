import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import ts from 'typescript'

const source = readFileSync(new URL('../src/label-print.ts', import.meta.url), 'utf8')
const { outputText } = ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 } })
const { defaultLabel, labelPaper, orientLabel, labelLayout } = await import('data:text/javascript;base64,' + Buffer.from(outputText).toString('base64'))

test('30 × 40 mm labels fill the short edge and keep the same QR and caption size when rotated', () => {
  const upright = labelPaper(defaultLabel)
  const landscape = orientLabel(defaultLabel, true)
  const rotated = labelPaper(landscape)
  assert.deepEqual([upright.width, upright.height, upright.landscape, upright.gap], [30, 40, false, 0])
  assert.deepEqual([rotated.width, rotated.height, rotated.landscape], [40, 30, true])
  const layout = labelLayout(upright, 'S23-01-01')
  assert.equal(layout.side, 29)
  assert.equal(layout.caption, 'S23-01-01')
  assert.deepEqual(labelLayout(rotated, layout.caption), layout)
  assert.deepEqual(orientLabel(landscape, true), landscape)
  assert.deepEqual(orientLabel(landscape, false), defaultLabel)
  assert.equal(labelLayout(labelPaper({ ...defaultLabel, margin: 0 }), layout.caption).side, 30)
})

test('A4 retains its 190 mm QR and 48 point type in both directions, independent of custom spacing', () => {
  const settings = { ...defaultLabel, mode: 'a4', gap: 3, margin: 1 }
  for (const landscape of [false, true]) {
    const paper = labelPaper(orientLabel(settings, landscape))
    assert.deepEqual([paper.width, paper.height], landscape ? [297, 210] : [210, 297])
    assert.equal(paper.gap, 12)
    const layout = labelLayout(paper, 'S23-01-01')
    assert.equal(layout.side, 190)
    assert.equal(layout.font, 48 * 25.4 / 72)
  }
})

test('custom spacing and long slot codes fit without dropping characters or stretching the QR', () => {
  for (const code of ['A-1', 'S23-01-01', 'WMS0123456789ABCDEFGHIJKLMNOPQRS-100-100']) {
    for (const landscape of [false, true]) {
      const settings = orientLabel({ ...defaultLabel, width: 20.5, height: 25, margin: 1, gap: 2.5 }, landscape)
      const paper = labelPaper(settings)
      const { caption, side, font } = labelLayout(paper, code)
      const lines = caption.split('\n')
      assert.equal(lines.join(''), code)
      assert.ok(side > 0 && side <= 18.5 && font > 0)
      assert.ok(side + 2.5 + lines.length * 1.1 * font <= 23 + 1e-9)
      assert.ok(lines.every(line => line.length * 0.62 * font <= 18.5 + 1e-9))
    }
  }
})

test('blank, invalid or oversized inputs cannot produce a printable page rule', () => {
  for (const invalid of [{ width: '' }, { height: 0 }, { width: 501 }, { width: '30' }, { gap: NaN },
    { gap: '' }, { margin: -1 }, { margin: Infinity }, { margin: 14 }, { gap: 38 }])
    assert.equal(typeof labelPaper({ ...defaultLabel, ...invalid }), 'string')
})
