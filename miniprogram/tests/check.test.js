const { test } = require('node:test')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const os = require('node:os')
const path = require('node:path')
const { spawnSync } = require('node:child_process')

test('preflight accepts bound template conditions and rejects literal loading or completion conditions', () => {
  const root = path.resolve(__dirname, '..')
  const fixture = fs.mkdtempSync(path.join(os.tmpdir(), 'miniwms-template-check-'))
  try {
    fs.cpSync(path.join(root, 'app'), path.join(fixture, 'app'), { recursive: true })
    fs.mkdirSync(path.join(fixture, 'scripts'))
    const checker = path.join(fixture, 'scripts/check.js')
    fs.copyFileSync(path.join(root, 'scripts/check.js'), checker)
    const run = () => spawnSync(process.execPath, [checker], { encoding: 'utf8' })
    const valid = run()
    assert.equal(valid.status, 0, valid.stderr)
    const template = path.join(fixture, 'app/pages/web-login/index.wxml')
    const original = fs.readFileSync(template, 'utf8')
    for (const [bound, literal] of [['wx:if="{{loading}}"', 'wx:if="loading"'], ['wx:elif="{{!done}}"', 'wx:elif="!done"']]) {
      assert.ok(original.includes(bound))
      fs.writeFileSync(template, original.replace(bound, literal))
      const invalid = run()
      assert.notEqual(invalid.status, 0)
      assert.match(invalid.stderr, /must use \{\{ \}\} data binding/)
      assert.match(invalid.stderr, /pages\/web-login\/index\.wxml/)
    }
  } finally { fs.rmSync(fixture, { recursive: true, force: true }) }
})
