const { test, beforeEach } = require('node:test')
const assert = require('node:assert/strict')
const { fresh, mockWx, loadPage } = require('./helpers')
let app, writes
beforeEach(() => {
  fresh(); writes = []
  app = { user: { id: 5, displayName: '员工甲', role: 'OPERATOR', wechatBound: true },
    preferences: { weightUnit: 'JIN' }, ready: async () => {} }
  global.getApp = () => app
  mockWx(options => {
    if (options.url.endsWith('/csrf')) options.success({ statusCode: 200, data: { token: 'csrf' } })
    else {
      writes.push(options)
      options.success({ statusCode: 200, data: { ...app.user, displayName: options.data.displayName, employeeNameSet: true } })
    }
  })
})
test('saving an employee name updates the same account and the local profile without a password', async () => {
  const page = loadPage('pages/settings/index')
  await page.onShow()
  assert.equal(page.data.displayName, '员工甲')
  page.nameInput({ detail: { value: '  员工乙  ' } })
  await page.saveName()
  assert.equal(writes.length, 1)
  assert.ok(writes[0].url.endsWith('/api/auth/profile'))
  assert.deepEqual(writes[0].data, { displayName: '员工乙' })
  assert.equal(writes[0].method, 'PUT')
  assert.equal(app.user.id, 5)
  assert.equal(app.user.displayName, '员工乙')
  assert.equal(page.data.user.displayName, '员工乙')
  assert.equal(page.data.nameSaved, true)
  assert.equal(page.data.nameBusy, false)
})
test('invalid names never submit and a failed save keeps the existing employee name', async () => {
  const page = loadPage('pages/settings/index')
  await page.onShow()
  for (const value of ['   ', 'x'.repeat(101)]) {
    page.nameInput({ detail: { value } })
    await page.saveName()
    assert.match(page.data.nameError, /请填写员工姓名/)
  }
  assert.equal(writes.length, 0)
  page.nameInput({ detail: { value: '新姓名' } })
  wx.request = options => options.fail({ errMsg: 'offline' })
  await page.saveName()
  assert.equal(app.user.displayName, '员工甲')
  assert.equal(page.data.nameSaved, false)
  assert.equal(page.data.nameBusy, false)
  assert.match(page.data.nameError, /无法连接服务器/)
})
