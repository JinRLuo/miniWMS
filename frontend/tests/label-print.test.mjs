import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import ts from 'typescript'

const source = readFileSync(new URL('../src/label-print.ts', import.meta.url), 'utf8')
const { outputText } = ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 } })
const { defaultLabel, labelImage, labelPaper, loadWechatLabels, orientLabel, labelLayout } = await import('data:text/javascript;base64,' + Buffer.from(outputText).toString('base64'))

test('WeChat labels share one image per slot and never substitute web codes', async () => {
  const images = new Map()
  const ids = [3, 1, 4, 2]
  const calls = []
  assert.equal(defaultLabel.codeType, 'wechat')
  assert.equal(labelImage(3, 'wechat', images), undefined)
  assert.equal(labelImage(3, 'h5', images), '/api/slots/3/qrcode')
  const fetch = async id => { calls.push(id); return 'png' + id }
  await loadWechatLabels(ids, images, fetch, () => false)
  await loadWechatLabels(ids, images, fetch, () => false)
  assert.deepEqual(calls, ids)
  for (const id of ids) {
    assert.equal(labelImage(id, 'wechat', images), 'data:image/png;base64,png' + id)
    assert.equal(labelImage(id, 'h5', images), '/api/slots/' + id + '/qrcode')
  }
})

test('failed or cancelled batches stop requesting new codes and retry only missing ones', async () => {
  const images = new Map([[1, 'saved']])
  const ids = [1, 2, 3, 4, 5, 6]
  await assert.rejects(loadWechatLabels(ids, images, async id => {
    if (id === 2) throw new Error('denied')
    return String(id)
  }, () => false), /denied/)
  assert.deepEqual([...images.keys()], [1, 3, 4])
  const retried = []
  const fetch = async id => { retried.push(id); return String(id) }
  await loadWechatLabels(ids, images, fetch, () => true)
  assert.equal(retried.length, 0)
  await loadWechatLabels(ids, images, fetch, () => false)
  assert.deepEqual(retried, [2, 5, 6])
  assert.equal(images.size, ids.length)
})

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
