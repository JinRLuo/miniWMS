const { test, beforeEach } = require('node:test')
const assert = require('node:assert/strict')
const { fresh, mockWx, loadPage } = require('./helpers')
const ticket = 'a'.repeat(32)
let app, calls, expiresAt
beforeEach(() => {
  fresh(); calls = []; expiresAt = Date.now() + 300000
  app = { user: { id: 5, displayName: '微信用户5', role: 'OPERATOR', approved: true }, webLoginTicket: '',
    ready: async () => {}, refreshAccess: async () => {} }
  global.getApp = () => app
  mockWx(options => {
    const path = new URL(options.url).pathname
    calls.push({ path, data: options.data })
    if (path.endsWith('/csrf')) options.success({ statusCode: 200, data: { token: 'csrf' } })
    else if (path.includes('/web/scan/')) options.success({ statusCode: 200, data: { state: 'WAITING', verificationCode: '123456', expiresAt } })
    else if (path.endsWith('/confirm') || path.endsWith('/cancel')) options.success({ statusCode: 204 })
    else assert.fail('Unexpected request: ' + path)
  })
})
async function open(scene = ticket) {
  const page = loadPage('pages/web-login/index')
  page.onLoad({ scene })
  await page.onShow()
  return page
}
test('scanning the webpage code shows the account and verification code and requires explicit confirmation', async () => {
  const page = await open()
  assert.equal(page.data.verificationCode, '123456')
  assert.match(page.data.account, /账号 #5/)
  assert.equal(calls.filter(call => call.path.endsWith('/confirm')).length, 0)
  await page.confirm()
  assert.deepEqual(calls.find(call => call.path.endsWith('/confirm')).data, { ticket })
  assert.equal(page.data.done, true)
  assert.equal(app.webLoginTicket, '')
  await page.confirm()
  assert.equal(calls.filter(call => call.path.endsWith('/confirm')).length, 1)
})
test('cancelling invalidates the web login request without confirming it', async () => {
  const page = await open()
  await page.cancel()
  assert.equal(page.data.cancelled, true)
  assert.equal(page.data.done, true)
  assert.equal(app.webLoginTicket, '')
  assert.deepEqual(calls.find(call => call.path.endsWith('/cancel')).data, { ticket })
  assert.ok(!calls.some(call => call.path.endsWith('/confirm')))
})
test('a pending account must be approved before it can confirm a browser login', async () => {
  app.user.approved = false
  const page = await open()
  assert.equal(page.data.pending, true)
  assert.match(page.data.error, /尚未授权/)
  await page.confirm()
  assert.equal(calls.length, 0)
  app.user.approved = true
  await page.refresh()
  assert.equal(page.data.verificationCode, '123456')
})
test('expired tickets never send a confirmation', async () => {
  expiresAt = Date.now() - 1
  const page = await open()
  await page.confirm()
  assert.match(page.data.error, /已过期/)
  assert.ok(!calls.some(call => call.path.endsWith('/confirm')))
})
test('malformed tickets never request login information or confirm', async () => {
  const invalid = await open('%invalid')
  assert.match(invalid.data.error, /登录码无效/)
  assert.equal(calls.length, 0)
})
