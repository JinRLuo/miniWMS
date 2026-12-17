import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import ts from 'typescript'
import { parse, compileScript } from '@vue/compiler-sfc'
import { createRenderer, h } from 'vue'

function moduleUrl(source, replacements = {}) {
  for (const [from, to] of Object.entries({ vue: import.meta.resolve('vue'), ...replacements }))
    source = source.replaceAll("'" + from + "'", JSON.stringify(to))
  const { outputText } = ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 } })
  return 'data:text/javascript;base64,' + Buffer.from(outputText).toString('base64')
}
const read = name => readFileSync(new URL('../src/' + name, import.meta.url), 'utf8')
const api = moduleUrl('export const api = (...args) => globalThis.warehouseAccessApi(...args); export const errorMessage = error => error.message')
const source = read('components/Users.vue').replace('</script>', 'defineExpose({ load, users, warehouses, pendingCount, rows, open, form, dialog, save });\n</script>')
const { descriptor } = parse(source)
const { default: Users } = await import(moduleUrl(compileScript(descriptor, { id: 'warehouse-access-test' }).content, {
  '../api': api, './AppSelect.vue': moduleUrl('export default {}'), 'lucide-vue-next': import.meta.resolve('lucide-vue-next'),
}))
Users.render = () => null
const renderer = createRenderer({ createElement: type => ({ type }), createComment: () => ({}), insert() {}, remove() {}, parentNode: () => null, nextSibling: () => null })

test('administrators can assign individual warehouses and revoke all of them without preselecting access', async () => {
  let component, submitted
  const requests = []
  const users = [
    { id: 3, username: 'new', displayName: '新员工', role: 'OPERATOR', active: true, approved: true, warehouseIds: [] },
    { id: 4, username: 'existing', displayName: '旧员工', role: 'OPERATOR', active: true, approved: true, warehouseIds: [2] },
  ]
  globalThis.warehouseAccessApi = async (path, body, method) => {
    requests.push(path)
    if (path === '/admin/users') return structuredClone(users)
    if (path === '/admin/warehouses') return [{ id: 1, name: '零食仓库' }, { id: 2, name: '鱼胶仓库' }]
    submitted = { path, body: JSON.parse(JSON.stringify(body)), method }
  }
  const app = renderer.createApp({ render: () => h(Users, { currentUserId: 1, ref: value => { component = value } }) })
  app.mount({})
  try {
    await component.load()
    assert.ok(requests.includes('/admin/warehouses'))
    assert.equal(component.pendingCount, 1)
    component.dialog = { showModal() {}, close() {} }
    component.open(component.users[0])
    assert.equal(component.form.status, '已启用')
    assert.deepEqual([...component.form.warehouseIds], [])
    component.form.warehouseIds = [1]
    await component.save()
    assert.equal(submitted.path, '/admin/users/3')
    assert.equal(submitted.method, 'PUT')
    assert.deepEqual(submitted.body.warehouseIds, [1])
    assert.equal(submitted.body.approved, true)
    component.open(component.users[1])
    component.form.warehouseIds.push(1)
    assert.deepEqual([...component.users[1].warehouseIds], [2])
    component.form.warehouseIds = []
    await component.save()
    assert.equal(submitted.path, '/admin/users/4')
    assert.deepEqual(submitted.body.warehouseIds, [])
  } finally { app.unmount(); delete globalThis.warehouseAccessApi }
})

test('one account status preserves pending and disabled accounts and changes access only on save', async () => {
  const employee = { id: 4, username: 'staff', displayName: '员工', role: 'OPERATOR', warehouseIds: [2] }
  let component, saved
  globalThis.warehouseAccessApi = async (path, body) => {
    if (path === '/admin/users' || path === '/admin/warehouses') return []
    assert.equal(path, '/admin/users/4')
    saved = JSON.parse(JSON.stringify(body))
  }
  const app = renderer.createApp({ render: () => h(Users, { currentUserId: 1, ref: value => { component = value } }) })
  app.mount({})
  try {
    for (const approved of [false, true]) {
      component.open({ ...employee, active: false, approved })
      assert.equal(component.form.status, '已停用')
      await component.save()
      assert.equal(saved.active, false)
      assert.equal(Object.hasOwn(saved, 'approved'), false)
    }
    component.open({ ...employee, active: true, approved: false })
    assert.equal(component.form.status, '待授权')
    for (const [status, active, approved] of [['待授权', true, false], ['已启用', true, true], ['已停用', false, undefined]]) {
      component.form.status = status
      await component.save()
      assert.equal(saved.active, active)
      assert.equal(saved.approved, approved)
      assert.deepEqual(saved.warehouseIds, [2])
    }
  } finally { app.unmount(); delete globalThis.warehouseAccessApi }
})

const appSource = read('App.vue').replace('</script>', 'defineExpose({ warehouses, warehouseId, warehouseAccessLoaded, workspaceReady, page, navigation, prepareWarehouse, refreshApproval, opening, dataError, stockNeedsRefresh, refreshAfterStockSave, retryData });\n</script>')
const appDescriptor = parse(appSource).descriptor
const stub = moduleUrl('export default {}')
test('history requests and CSV exports send exactly one selected warehouse with the same filters', async t => {
  const realApi = moduleUrl(read('api.ts'))
  const source = read('components/History.vue').replace('</script>', 'defineExpose({ exportLink, form, apply, paginate, choose });\n</script>')
  const { default: History } = await import(moduleUrl(compileScript(parse(source).descriptor, { id: 'history-test' }).content, {
    '../api': realApi, '../model': moduleUrl(read('model.ts')), '../weight': moduleUrl('export const useWeight = () => ({})'),
    '../features': moduleUrl('export const showTransfers = true'), 'lucide-vue-next': import.meta.resolve('lucide-vue-next'),
    './FishSpecFilter.vue': stub, './AppSelect.vue': stub, './DateInput.vue': stub,
  }))
  History.render = () => null
  const { setWarehouse } = await import(realApi)
  const urls = []
  t.mock.method(globalThis, 'fetch', async path => {
    urls.push(new URL(path, 'http://localhost'))
    return Response.json({ rows: [], more: true })
  })
  globalThis.window = { setTimeout, clearTimeout }
  t.after(() => { delete globalThis.window })
  for (const id of [1, 2]) {
    setWarehouse(id)
    let page
    const app = renderer.createApp({ render: () => h(History, { zone: 'Asia/Shanghai', today: '2026-12-02',
      mobile: false, ownOnly: id === 1, warehouse: { id, type: id === 1 ? 'GENERAL' : 'FISH_MAW' },
      initialSlot: '', slots: [], products: [], operators: [], ref: value => { page = value } }) })
    app.mount({})
    try {
      assert.deepEqual(urls.at(-1).searchParams.getAll('warehouseId'), [String(id)])
      page.form.document = 'DOC-1'
      page.apply()
      page.paginate(1)
      assert.equal(urls.at(-1).searchParams.get('page'), '2')
      const csv = new URL(page.exportLink, 'http://localhost')
      page.choose('transfers')
      assert.equal(urls.at(-1).pathname, '/api/stock/transfers')
      for (const url of [csv, ...urls.slice(-3)]) {
        assert.deepEqual(url.searchParams.getAll('warehouseId'), [String(id)])
        assert.equal(url.searchParams.get('mine'), id === 1 ? 'true' : null)
        assert.equal(url.searchParams.get('document'), 'DOC-1')
      }
      assert.equal(csv.pathname, '/api/stock/movements.csv')
      assert.ok(!csv.searchParams.has('page'))
      await new Promise(resolve => setImmediate(resolve))
    } finally { app.unmount() }
  }
})
const weight = moduleUrl("export const weightUnitKey = Symbol('weight-unit')")
const appApi = moduleUrl('export const api = (...args) => globalThis.warehouseAccessApi(...args); export class ApiError extends Error {}; export const errorMessage = error => error.message; export const setWarehouse = id => { globalThis.selectedWarehouse = id }')
const replacements = {
  './api': appApi, './branding': moduleUrl(read('branding.ts'), { './api': appApi }), './model': moduleUrl(read('model.ts')), './weight': weight, './features': moduleUrl('export const showTransfers = false'),
  'lucide-vue-next': import.meta.resolve('lucide-vue-next'),
}
for (const name of ['AppSelect', 'DemoWarehouse', 'Dashboard', 'StockForm', 'CatalogView', 'History', 'Reports', 'Users', 'Warehouses', 'BrandingSettings', 'Settings', 'WeChatLogin', 'EmployeeName'])
  replacements['./components/' + name + '.vue'] = stub
const { default: Workspace } = await import(moduleUrl(compileScript(appDescriptor, { id: 'workspace-access-test' }).content, replacements))
Workspace.render = () => null

function mountWorkspace(t, path, request) {
  const previous = Object.fromEntries(['window', 'location', 'localStorage', 'history', 'matchMedia'].map(key => [key, globalThis[key]]))
  globalThis.window = new EventTarget()
  globalThis.location = new URL(path, 'http://localhost')
  const storage = new Map()
  globalThis.localStorage = { getItem: key => storage.get(key), setItem: (key, value) => storage.set(key, value) }
  globalThis.history = { replaceState: (_state, _title, url) => { globalThis.location = new URL(url, location) } }
  globalThis.matchMedia = () => ({ matches: false })
  globalThis.warehouseAccessApi = request
  let component
  const app = renderer.createApp({ render: () => h(Workspace, { ref: value => { component = value } }) })
  app.mount({})
  t.after(() => {
    app.unmount()
    for (const [key, value] of Object.entries(previous)) {
      if (value === undefined) delete globalThis[key]
      else globalThis[key] = value
    }
    delete globalThis.warehouseAccessApi
    delete globalThis.selectedWarehouse
  })
  return component
}

test('an administrator without warehouses can manage accounts and newly granted warehouses load without another login', async t => {
  const requests = []
  let granted = []
  const component = mountWorkspace(t, '/admin/users?warehouse=2', async path => {
    requests.push(path)
    if (path === '/branding') return { name: '小满库存助手', logoUrl: null }
    if (path === '/auth/me') return { id: 1, displayName: '管理员', role: 'ADMIN', approved: true, employeeNameSet: true }
    if (path === '/warehouses') return granted
    if (path === '/auth/preferences') return { weightUnit: 'JIN' }
    if (path === '/reports/summary') return { zone: 'Asia/Shanghai', today: '2026-12-02' }
    if (path === '/stock/context') return { historyOperators: [] }
    if (['/products', '/shelves', '/slots'].includes(path)) return []
    assert.fail('Unexpected request: ' + path)
  })
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(component.opening, false)
  assert.equal(component.page, 'users')
  assert.equal(component.warehouseAccessLoaded, true)
  assert.equal(component.workspaceReady, false)
  assert.deepEqual(component.navigation.map(item => item.id), ['warehouses', 'users', 'branding', 'settings'])
  assert.ok(!requests.includes('/stock/context'))
  granted = [{ id: 1, name: '零食仓库', type: 'GENERAL' }]
  await component.refreshApproval()
  assert.equal(component.warehouseId, 1)
  assert.equal(globalThis.selectedWarehouse, 1)
  assert.equal(component.workspaceReady, true)
  assert.ok(requests.includes('/stock/context'))
  assert.equal(component.page, 'users')
})

test('retrying a failed refresh after a confirmed stock write only fetches inventory', async t => {
  const requests = []
  let refreshFails = false
  const component = mountWorkspace(t, '/admin/operations?warehouse=2', async (path, body) => {
    requests.push({ path, body })
    if (path === '/branding') return { name: '小满库存助手', logoUrl: null }
    if (path === '/auth/me') return { id: 1, role: 'OPERATOR', approved: true, employeeNameSet: true }
    if (path === '/warehouses') return [{ id: 2, name: '鱼胶仓库', type: 'FISH_MAW' }]
    if (path === '/auth/preferences') return { weightUnit: 'JIN' }
    assert.equal(path, '/stock/context')
    if (refreshFails) throw new Error('refresh failed')
    return { locations: [], zone: 'Asia/Shanghai', today: '2026-12-03', historyProducts: [], historySlots: [] }
  })
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(component.workspaceReady, true)
  assert.equal(component.page, 'operations')
  refreshFails = true
  await component.refreshAfterStockSave()
  assert.equal(component.stockNeedsRefresh, true)
  assert.equal(component.dataError, 'refresh failed')
  requests.length = 0
  refreshFails = false
  await component.retryData()
  assert.deepEqual(requests, [{ path: '/stock/context', body: undefined }])
  assert.equal(component.stockNeedsRefresh, false)
  assert.equal(component.dataError, '')
})
