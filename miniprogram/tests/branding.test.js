const { test, beforeEach } = require('node:test')
const assert = require('node:assert/strict')
const { fresh, mockWx, loadPage, instance } = require('./helpers')

let app, request, active, branding
beforeEach(() => {
  fresh()
  mockWx(options => { request = options })
  global.App = definition => { app = instance(definition) }
  global.getApp = () => app
  global.getCurrentPages = () => [active]
  require('../app/app')
  app.ready = async () => { throw new Error('offline') }
  branding = require('../app/utils/branding')
})

test('the public brand updates login without a session, then follows the user to settings, QR errors and shares', async () => {
  app.onShow({})
  const { baseUrl } = require('../app/config')
  assert.equal(request.url, baseUrl + '/api/branding')
  assert.equal(request.header?.Cookie, undefined)
  active = loadPage('pages/login/index')
  await active.onShow()
  assert.equal(active.data.brand.name, '小满库存助手')
  const logoUrl = '/api/branding/logo.png?v=abc-987'
  const expected = { name: '南海商行', logo: baseUrl + logoUrl }
  const loading = branding.refreshBranding()
  request.success({ statusCode: 200, data: { name: expected.name, logoUrl } })
  await loading
  assert.deepEqual(active.data.brand, expected)
  active.logoFailed()
  assert.equal(active.data.brand.logo, '/assets/brand-logo.png')
  for (const page of ['web-login', 'settings']) {
    active = loadPage('pages/' + page + '/index')
    await active.onShow()
    assert.deepEqual(active.data.brand, expected)
    assert.deepEqual(active.onShareAppMessage(), { path: '/pages/login/index', title: expected.name, imageUrl: expected.logo })
  }
  assert.throws(() => require('../app/utils/model').scanToken('oops'), /南海商行/)
  fresh()
  const cached = require('../app/utils/branding')
  const retry = cached.refreshBranding()
  request.fail({ errMsg: 'offline' })
  await retry
  assert.deepEqual(cached.getBranding(), expected)
})

test('foreground refresh updates the home title and restores the bundled logo when cleared', async () => {
  const titles = []
  wx.setNavigationBarTitle = ({ title }) => titles.push(title)
  active = loadPage('pages/home/index')
  for (const data of [{ name: '渔港', logoUrl: '/api/branding/logo.png?v=ade' }, { name: '小满库存助手', logoUrl: null }]) {
    app.onShow({})
    active.onShow()
    const loading = branding.refreshBranding()
    request.success({ statusCode: 200, data })
    await loading
    assert.equal(titles.at(-1), data.name)
    assert.equal(active.onShareAppMessage().title, data.name)
  }
  assert.equal(active.onShareAppMessage().imageUrl, '/assets/brand-logo.png')
})
