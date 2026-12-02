const { test } = require('node:test')
const assert = require('node:assert/strict')
const { spawn } = require('node:child_process')
const { existsSync } = require('node:fs')
const path = require('node:path')
const { setTimeout: delay } = require('node:timers/promises')
const { fresh, mockWx, instance, loadPage } = require('./helpers')

test('native client against an isolated Spring backend: session, units, retry, QR, role scope and employee names',
  { skip: process.env.WMS_MINIPROGRAM_SMOKE !== '1', timeout: 60000 }, async t => {
    const root = path.resolve(__dirname, '../..')
    const jar = path.join(root, 'backend/target/miniwms-1.1.0.jar')
    assert.ok(existsSync(jar), 'First run: mvn -f backend/pom.xml package -DskipTests')
    const server = spawn('java', ['-Dloader.main=com.miniwms.SmokeBackend',
      '-Dloader.path=' + path.join(root, 'backend/target/test-classes'), '-cp', jar, 'org.springframework.boot.loader.launch.PropertiesLauncher', '--server.port=0', '--server.address=127.0.0.1',
      '--spring.profiles.active=default,test-wechat-fixture', '--spring.datasource.url=jdbc:h2:mem:miniprogram_smoke;MODE=MySQL;DATABASE_TO_LOWER=TRUE',
      '--wms.wechat.require-approval=false', '--spring.datasource.username=sa', '--spring.datasource.password=', '--wms.demo=true', '--wms.admin-password='],
    { cwd: root, stdio: ['ignore', 'pipe', 'pipe'] })
    t.after(() => server.kill('SIGTERM'))
    let logs = ''
    server.stdout.on('data', data => { logs += data.toString() })
    server.stderr.on('data', data => { logs += data.toString() })
    let port
    for (let i = 0; i < 200; i++) {
      const match = logs.match(/Tomcat started on port (\d+)/)
      if (match && logs.includes('SMOKE_READY')) { port = Number(match[1]); break }
      if (server.exitCode !== null) assert.fail('Demo backend failed: ' + logs.slice(-3000))
      await delay(100)
    }
    assert.ok(port, 'Backend did not start: ' + logs.slice(-3000))
    fresh()
    const requests = []
    let loseNextWrite = false
    const storage = mockWx(async options => {
      try {
        const url = new URL(options.url)
        requests.push(url.pathname)
        const headers = options.header
        const body = options.method === 'GET' || options.data === undefined ? undefined :
          headers['Content-Type'] === 'application/x-www-form-urlencoded' ? new URLSearchParams(options.data).toString() : JSON.stringify(options.data)
        const response = await fetch('http://127.0.0.1:' + port + url.pathname + url.search, { method: options.method, headers, body })
        const raw = await response.text()
        if (loseNextWrite && url.pathname === '/api/stock/in') {
          loseNextWrite = false; options.fail({ errMsg: 'request:fail timeout after commit' }); return
        }
        options.success({ statusCode: response.status, data: raw ? JSON.parse(raw) : '', cookies: response.headers.getSetCookie(), header: {} })
      } catch (error) { options.fail(error) }
    })
    let redirects = 0
    wx.reLaunch = () => { redirects++ }
    global.getCurrentPages = () => [{ route: 'pages/home/index' }]
    let definition
    global.App = value => { definition = value }
    require('../app/app')
    const app = instance(definition)
    global.getApp = () => app
    app.onLaunch()
    const { api, clearSession } = require('../app/utils/api')
    async function fixtureLogin(code) {
      clearSession()
      app._ready = null
      wx.login = options => options.success({ code })
      await app.ready()
    }
    await fixtureLogin('admin')
    assert.equal(app.user.role, 'ADMIN')
    assert.equal(app.warehouse.type, 'FISH_MAW')
    const home = loadPage('pages/home/index')
    await home.load()
    assert.equal(home.data.admin, true)
    assert.equal(home.data.metrics.length, 4)
    assert.equal(home.data.error, '')
    const inventory = loadPage('pages/inventory/index')
    await inventory.load()
    assert.ok(inventory.data.shown.length > 0)
    const settings = loadPage('pages/settings/index')
    await settings.onShow()
    settings.unit({ currentTarget: { dataset: { unit: 'GRAM' } } })
    await settings.save()
    assert.equal(app.preferences.weightUnit, 'GRAM')
    assert.equal((await api('/auth/preferences')).weightUnit, 'GRAM')
    const operation = loadPage('pages/operations/index')
    await operation.load()
    const slot = operation.data.slots.find(row => row.quantity > 0)
    assert.ok(slot)
    operation.select(slot)
    operation.input({ currentTarget: { dataset: { field: 'quantity' } }, detail: { value: '0.5' } })
    operation.input({ currentTarget: { dataset: { field: 'pieceCount' } }, detail: { value: '1' } })
    loseNextWrite = true
    await operation.submit()
    assert.ok(operation.data.pending)
    assert.equal(operation.data.pending.body.quantity, 0.001)
    assert.equal(operation.data.pending.body.pieceCount, 1)
    delete require.cache[require.resolve('../app/pages/operations/index')]
    const retry = loadPage('pages/operations/index')
    await retry.load()
    await Promise.all([retry.send(), retry.send()])
    assert.equal(retry.data.pending, null)
    assert.equal(retry.data.error, '')
    const after = await api('/slots/by-code/' + slot.code)
    assert.equal(after.quantity, Number((slot.quantity + 0.001).toFixed(3)))
    assert.equal(after.pieceCount, slot.pieceCount + 1)
    assert.equal(retry.data.quantity, '')
    assert.equal(retry.data.pieceCount, '')
    const qr = await fetch('http://127.0.0.1:' + port + '/api/slots/' + slot.id + '/qrcode', {
      headers: { Cookie: [...storage.values()][0].JSESSIONID ? 'JSESSIONID=' + [...storage.values()][0].JSESSIONID : '' },
    })
    assert.equal(qr.status, 200)
    const history = loadPage('pages/history/index')
    await history.initialize()
    assert.ok(history.data.rows.length > 0)
    await api('/auth/logout', undefined, 'POST')
    await fixtureLogin('mp-smoke-operator')
    const operatorAccount = app.user
    assert.equal(app.warehouse, null, 'A new operator needs an explicit warehouse grant')
    assert.equal(app.destination(), '/pages/pending/index')
    await fixtureLogin('admin')
    await api('/admin/users/' + operatorAccount.id, { ...operatorAccount, warehouseIds: [2] }, 'PUT')
    await fixtureLogin('mp-smoke-operator')
    assert.deepEqual(app.warehouses.map(row => row.id), [2])
    await settings.onShow()
    settings.nameInput({ detail: { value: '小程序验收操作员' } })
    await settings.saveName()
    assert.equal(settings.data.nameError, '')
    assert.equal(app.user.displayName, '小程序验收操作员')
    const start = requests.length
    await home.load()
    assert.equal(home.data.admin, false)
    assert.equal(home.data.recent.length, 0)
    assert.ok(!requests.slice(start).includes('/api/reports/summary'))
    const beforeInventory = requests.length
    await inventory.load()
    assert.equal(requests.length, beforeInventory, 'Operator inventory guard must not request admin data')
    await assert.rejects(api('/products'), error => error.status === 403)
    operation._owner = app.user.id
    await operation.load()
    operation.select(slot)
    operation.input({ currentTarget: { dataset: { field: 'quantity' } }, detail: { value: '0.001' } })
    operation.input({ currentTarget: { dataset: { field: 'pieceCount' } }, detail: { value: '1' } })
    await operation.submit()
    assert.equal(operation.data.error, '')
    await history.initialize()
    assert.equal(history.data.rows.length, 1)
    assert.equal(history.data.rows[0].operator, '小程序验收操作员')
    await assert.rejects(api('/auth/password', {}, 'PUT'), error => error.status === 403)
    await fixtureLogin('admin')
    await history.initialize()
    const selectedOperator = history.data.operators.findIndex(row => row.id === operatorAccount.id)
    assert.ok(selectedOperator > 0)
    history.operator({ detail: { value: String(selectedOperator) } })
    await history.apply()
    assert.equal(history.data.rows.length, 1)
    assert.equal(history.data.rows[0].operator, '小程序验收操作员')
    await history.reset()
    assert.ok(history.data.rows.some(row => row.operator !== '小程序验收操作员'))
    assert.deepEqual(app.warehouses.map(row => row.name), ['零食仓库', '鱼胶仓库'])
    const fishBalance = after.quantity
    app.switchWarehouse(1)
    await home.load()
    assert.equal(home.data.fish, false)
    assert.equal(home.data.warehouse, '零食仓库')
    assert.ok(home.data.metrics[0].value.includes('件'))
    await inventory.load()
    assert.ok(inventory.data.shown.every(row => row.warehouseId === 1))
    await operation.load()
    const snack = operation.data.slots.find(row => row.quantity > 0)
    assert.ok(snack)
    operation.select(snack)
    assert.equal(operation.data.unit, snack.unit)
    const input = value => operation.input({ currentTarget: { dataset: { field: 'quantity' } }, detail: { value } })
    input('0.5')
    assert.throws(() => operation.validate(), /整数/)
    input('2')
    loseNextWrite = true
    await operation.submit()
    assert.equal(operation.data.pending.body.quantity, 2)
    assert.throws(() => app.switchWarehouse(2), /确认/)
    await operation.send()
    assert.equal(operation.data.error, '')
    assert.equal(operation.data.result.amount, (snack.quantity + 2) + ' ' + snack.unit)
    assert.equal((await api('/slots/by-code/' + snack.code)).quantity, snack.quantity + 2)
    await history.initialize()
    assert.equal(history.data.fish, false)
    const productIndex = history.data.products.findIndex(row => row.id === snack.productId)
    assert.ok(productIndex > 0)
    history.product({ detail: { value: String(productIndex) } })
    await history.apply()
    assert.ok(history.data.rows.length > 0)
    assert.ok(history.data.rows.every(row => row.unit === snack.unit))
    assert.ok(history.data.rows.every(row => !row.amount.includes('克')))
    app.switchWarehouse(2)
    assert.equal((await api('/slots/by-code/' + slot.code)).quantity, Number((fishBalance + 0.001).toFixed(3)))
    await assert.rejects(api('/stock/in', { requestId: require('../app/utils/model').requestId(), slotId: snack.id,
      productId: snack.productId, quantity: 1 }), error => error.status === 400 || error.status === 409)
    // Exercise administrator cell lifecycle against real HTTP and the same stock ledger.
    const demoShelf = await api('/shelves', { code: 'SMOKELIFE', name: '生命周期验收', layerCount: 1, warehouseId: 2, cellCounts: [2] })
    const demoCells = (await api('/slots')).filter(row => row.shelfId === demoShelf.id)
    const demoCell = demoCells[0]
    await api('/slots/' + demoCell.id, { productId: slot.productId, active: true }, 'PUT')
    await api('/stock/in', { requestId: require('../app/utils/model').requestId(), slotId: demoCell.id, productId: slot.productId, quantity: 1.25, pieceCount: 17 })
    const unbindBody = { requestId: require('../app/utils/model').requestId(), productId: slot.productId, expectedQuantity: 1.25, expectedPieceCount: 17, note: '解绑验收' }
    const unbound = await api('/slots/' + demoCell.id + '/unbind', unbindBody)
    assert.equal(unbound.changes[0].afterQty, 0)
    assert.equal(unbound.changes[0].afterPieces, 0)
    assert.deepEqual(await api('/slots/' + demoCell.id + '/unbind', unbindBody), unbound)
    const vacant = await api('/slots/by-code/' + demoCell.code)
    assert.equal(vacant.productId, null)
    assert.equal(vacant.active, true)
    await api('/slots/' + demoCell.id, undefined, 'DELETE')
    await assert.rejects(api('/slots/by-code/' + demoCell.code), error => error.status === 404)
    const archivedHistory = await api('/stock/movements?slotId=' + demoCell.id)
    assert.equal(archivedHistory.rows.length, 2)
    assert.match(archivedHistory.rows[0].note, /解绑商品/)
    await api('/shelves/' + demoShelf.id, { code: demoShelf.code, name: demoShelf.name, layerCount: 1, warehouseId: 2, cellCounts: [0] }, 'PUT')
    assert.equal((await api('/slots')).filter(row => row.shelfId === demoShelf.id).length, 0)
    await api('/shelves/' + demoShelf.id, { code: demoShelf.code, name: demoShelf.name, layerCount: 1, warehouseId: 2, cellCounts: [2] }, 'PUT')
    assert.deepEqual((await api('/slots')).filter(row => row.shelfId === demoShelf.id).map(row => row.cellNo), [3, 4])
    // Product edits and deletion retain the ledger and show the same price in both inventory views.
    const priced = await api('/products', { sku: 'SMOKE-PRICE', name: '单价测试', variety: '单价鱼胶', headCount: 33,
      unit: '斤', active: true, warehouseId: 2, unitPrice: 128.5 })
    const priceCell = (await api('/slots')).find(row => row.shelfId === demoShelf.id)
    await api('/slots/' + priceCell.id, { productId: priced.id, active: true }, 'PUT')
    await api('/stock/in', { requestId: require('../app/utils/model').requestId(), slotId: priceCell.id,
      productId: priced.id, quantity: 0.5, pieceCount: 2 })
    await assert.rejects(api('/products/' + priced.id, undefined, 'DELETE'), error => error.status === 409)
    await api('/products/' + priced.id, { ...priced, variety: '更名鱼胶', unitPrice: 228.5 }, 'PUT')
    await inventory.load()
    inventory.tab({ currentTarget: { dataset: { tab: 'slot' } } })
    assert.equal(inventory.data.shown.find(row => row.id === priceCell.id).unitPriceLabel, '228.50 元/500g')
    inventory.tab({ currentTarget: { dataset: { tab: 'product' } } })
    assert.equal(inventory.data.shown.find(row => row.id === priced.id).unitPriceLabel, '228.50 元/500g')
    await api('/slots/' + priceCell.id + '/unbind', { requestId: require('../app/utils/model').requestId(),
      productId: priced.id, expectedQuantity: 0.5, expectedPieceCount: 2 })
    await api('/products/' + priced.id, undefined, 'DELETE')
    assert.ok(!(await api('/products')).some(row => row.id === priced.id))
    const preserved = await api('/stock/movements?productId=' + priced.id)
    assert.equal(preserved.rows.length, 2)
    assert.ok(preserved.rows.every(row => row.product === '更名鱼胶 · 33头'))
    assert.equal((await api('/stock/context')).historyProducts.find(row => row.id === priced.id).deleted, true)
    await api('/auth/logout', undefined, 'POST')
  })
