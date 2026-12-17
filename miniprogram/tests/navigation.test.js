const { test, beforeEach } = require('node:test')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const { fresh, mockWx, instance, loadPage } = require('./helpers')

beforeEach(() => { fresh(); mockWx() })

test('every registered page shares the mini program entry with the default name and cover', () => {
  const { pages } = require('../app/app.json')
  const imageUrl = '/assets/brand-logo.png'
  assert.ok(fs.existsSync(path.join(__dirname, '../app', imageUrl)))
  for (const route of pages) {
    const page = loadPage(route)
    assert.deepEqual(page.onShareAppMessage({ from: 'menu' }), {
      path: '/' + pages[0],
      title: '小满库存助手',
      imageUrl,
    }, route)
  }
})

test('the tab bar starts on the current route and skips identical updates', () => {
  let definition
  global.Component = value => { definition = value }
  global.getCurrentPages = () => [{ route: 'pages/inventory/index' }]
  global.getApp = () => ({ user: { role: 'ADMIN' } })
  require('../app/custom-tab-bar/index')
  const bar = instance({ ...definition.methods, data: definition.data })
  definition.lifetimes.attached.call(bar)
  assert.equal(bar.data.selected, 'inventory')
  assert.equal(bar.data.tabs.length, 4)
  bar.setData = () => assert.fail('Returning to the same tab should not redraw navigation')
  bar.update('inventory', 'ADMIN')
})

test('admin/operator tabs keep permissions, ignore hidden destinations and use local icons', () => {
  let definition
  global.Component = value => { definition = value }
  require('../app/custom-tab-bar/index')
  const bar = instance(Object.assign({}, definition.methods, { data: definition.data }))
  const destinations = []
  const app = { historySlot: 19 }
  global.getApp = () => app
  global.getCurrentPages = () => [{ route: 'pages/home/index' }]
  wx.switchTab = options => destinations.push(options.url)
  bar.update('home', 'ADMIN')
  assert.deepEqual(bar.data.tabs.map(tab => tab.key), ['home', 'operations', 'inventory', 'history'])
  for (const tab of bar.data.tabs) {
    for (const tone of ['active', 'muted']) {
      assert.ok(fs.existsSync(path.join(__dirname, '../app/assets/icons', tab.icon + '-' + tone + '.png')))
    }
  }
  bar.update('home', 'OPERATOR')
  bar.switchTab({ currentTarget: { dataset: { key: 'inventory' } } })
  bar.switchTab({ currentTarget: { dataset: { key: 'settings' } } })
  assert.deepEqual(destinations, [])
  bar.switchTab({ currentTarget: { dataset: { key: 'history' } } })
  assert.deepEqual(destinations, ['/pages/history/index'])
  assert.equal(app.historySlot, '')
})

test('a failed data load still selects the current navigation tab', async () => {
  const updates = []
  global.getApp = () => ({ user: null, ready: async () => { throw new Error('offline') } })
  const page = instance({ data: { loading: true }, getTabBar: () => ({ update: (...args) => updates.push(args) }) })
  const app = await require('../app/utils/page').guard(page, 'history')
  assert.equal(app, null)
  assert.deepEqual(updates, [['history', null]])
  assert.equal(page.data.error, 'offline')
})

test('settings opens as a regular page and never changes a tab selection', async () => {
  const config = require('../app/app.json')
  assert.equal(config.pages[0], 'pages/login/index')
  assert.ok(config.pages.includes('pages/settings/index'))
  assert.ok(!config.tabBar.list.some(tab => tab.pagePath === 'pages/settings/index'))
  const destinations = []
  wx.navigateTo = options => destinations.push(options.url)
  loadPage('pages/home/index').settings()
  assert.deepEqual(destinations, ['/pages/settings/index'])
  global.getApp = () => ({ user: { role: 'ADMIN' }, preferences: { weightUnit: 'GRAM' }, ready: async () => {} })
  const page = loadPage('pages/settings/index')
  page.getTabBar = () => assert.fail('A secondary page must not access the tab bar')
  await page.onShow()
  assert.equal(page.data.unit, 'GRAM')
  for (const name of ['login', 'pending', 'settings']) {
    const template = fs.readFileSync(path.join(__dirname, '../app/pages', name, 'index.wxml'), 'utf8')
    assert.doesNotMatch(template, /bindtap="(?:login|logout)"|退出登录/)
  }
})
