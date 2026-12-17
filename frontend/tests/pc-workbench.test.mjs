import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import ts from 'typescript'
import { parse, compileScript } from '@vue/compiler-sfc'
import { createRenderer, h, KeepAlive, nextTick, ref } from 'vue'

function moduleUrl(source, replacements = {}) {
  for (const [from, to] of Object.entries({ vue: import.meta.resolve('vue'), ...replacements }))
    source = source.replaceAll("'" + from + "'", JSON.stringify(to))
  const { outputText } = ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 } })
  return 'data:text/javascript;base64,' + Buffer.from(outputText).toString('base64')
}
const read = name => readFileSync(new URL('../src/' + name, import.meta.url), 'utf8')
const stub = moduleUrl('export default {}')
const model = moduleUrl(read('model.ts'))
const weight = moduleUrl(read('weight.ts'), { './weight-values': moduleUrl(read('weight-values.ts')) })
const lucide = import.meta.resolve('lucide-vue-next')
const renderer = createRenderer({
  createElement: type => ({ type }),
  createComment: () => ({}),
  insert() {},
  remove() {},
  parentNode: () => null,
  nextSibling: () => null,
})
const tick = () => new Promise(resolve => setImmediate(resolve))
const paramsHelper = `export function params(values) {
  const query = new URLSearchParams()
  for (const [k, v] of Object.entries(values)) if (v !== '' && v !== undefined && v !== null) query.set(k, String(v))
  const s = query.toString()
  return s ? '?' + s : ''
}`

// 1. App.vue destination-scoped refresh & navigation
const appApi = moduleUrl(`export const api = (...args) => globalThis.pcWorkbenchAppApi(...args)
export class ApiError extends Error { constructor(status, message, code) { super(message); this.status = status; this.code = code } }
export const errorMessage = error => error.message
export const setWarehouse = id => { globalThis.pcWorkbenchWarehouse = id }`)
const appSource = read('App.vue').replace('</script>', `defineExpose({
  branding, logo, brandingReady, brandingError, refreshBranding, saveBranding, navigation, mobileNavigation,
  user, warehouses, warehouseId, workspaceReady, page, products, shelves, slots, summary,
  checkingStock, stockNeedsRefresh, stockLocked, lowStockRequest, historySlot, historyRequest, dataError,
  navigate, openLowStock, openHistory, action, switchWarehouse, locationChanged, refreshAfterStockSave,
});\n</script>`)
const appReplacements = {
  './api': appApi, './branding': moduleUrl(read('branding.ts'), { './api': appApi }), './model': model, './weight': weight, './features': moduleUrl('export const showTransfers = false'), 'lucide-vue-next': lucide,
}
for (const name of ['AppSelect', 'DemoWarehouse', 'Dashboard', 'StockForm', 'CatalogView', 'History', 'Reports', 'Users', 'Warehouses', 'BrandingSettings', 'Settings', 'WeChatLogin', 'EmployeeName'])
  appReplacements['./components/' + name + '.vue'] = stub
const { default: Workspace } = await import(moduleUrl(compileScript(parse(appSource).descriptor, { id: 'pc-app-test' }).content, appReplacements))
Workspace.render = () => null

function mountWorkspace(t, path, request) {
  const previous = Object.fromEntries(['window', 'location', 'localStorage', 'history', 'matchMedia'].map(key => [key, globalThis[key]]))
  const win = new EventTarget()
  win.scrollY = 0
  win.scrollTo = (_x, y) => { win.scrollY = y }
  globalThis.window = win
  globalThis.location = new URL(path, 'http://localhost')
  const storage = new Map()
  globalThis.localStorage = { getItem: key => storage.get(key), setItem: (key, value) => storage.set(key, value) }
  globalThis.history = {
    pushState: (_state, _title, url) => { globalThis.location = new URL(url, globalThis.location) },
    replaceState: (_state, _title, url) => { globalThis.location = new URL(url, globalThis.location) },
  }
  globalThis.matchMedia = () => ({ matches: false })
  globalThis.pcWorkbenchAppApi = request
  let component
  const app = renderer.createApp({ render: () => h(Workspace, { ref: value => { component = value } }) })
  app.mount({})
  t.after(() => {
    app.unmount()
    for (const [key, value] of Object.entries(previous)) {
      if (value === undefined) delete globalThis[key]
      else globalThis[key] = value
    }
    delete globalThis.pcWorkbenchAppApi
    delete globalThis.pcWorkbenchWarehouse
  })
  return component
}

test('public branding loads before login and refreshes the document and icons on focus', async t => {
  const meta = {}, link = {}
  globalThis.document = { querySelectorAll: selector => selector.startsWith('meta') ? [meta] : [link] }
  t.after(() => { delete globalThis.document })
  let result = { name: '南海商行', logoUrl: '/api/branding/logo.png?v=abc' }
  const component = mountWorkspace(t, '/admin', async path => {
    if (path === '/branding') return result
    throw new Error('not logged in')
  })
  await tick()
  assert.equal(component.user, undefined)
  assert.deepEqual(component.branding, result)
  assert.equal(document.title, '南海商行 · 仓储工作台')
  assert.equal(meta.content, result.name)
  assert.equal(link.href, result.logoUrl)
  result = { name: '小满库存助手', logoUrl: null }
  window.dispatchEvent(new Event('focus'))
  await tick()
  assert.equal(component.logo, '/brand-logo.png')
  assert.equal(link.href, component.logo)
  assert.equal(meta.content, result.name)
})

test('only desktop administrators can open software settings, including without a warehouse', async t => {
  const component = mountWorkspace(t, '/admin/branding', async path => {
    if (path === '/branding') throw new Error('offline')
    if (path === '/auth/me') return { id: 1, role: 'ADMIN', approved: true, employeeNameSet: true }
    if (path === '/warehouses') return []
    if (path === '/auth/preferences') return { weightUnit: 'JIN' }
    assert.fail('Unexpected request: ' + path)
  })
  await tick()
  assert.equal(component.page, 'branding')
  assert.equal(component.brandingReady, false)
  assert.equal(component.brandingError, 'offline')
  assert.equal(component.branding.name, '小满库存助手')
  assert.ok(component.navigation.some(item => item.id === 'branding'))
  assert.ok(!component.mobileNavigation.some(item => item.id === 'branding'))
  component.user.role = 'OPERATOR'
  assert.ok(!component.navigation.some(item => item.id === 'branding'))
})

test('saving branding updates the workspace immediately and ignores older public responses', async t => {
  globalThis.document = { querySelectorAll: () => [] }
  t.after(() => { delete globalThis.document })
  const saved = { name: '海味馆', logoUrl: '/api/branding/logo.png?v=123' }
  const update = { name: saved.name, logoPng: 'abc', removeLogo: false }
  let resolveRefresh
  const component = mountWorkspace(t, '/admin/branding', async (path, body, method) => {
    if (path === '/branding') return { name: '小满库存助手', logoUrl: null }
    if (path === '/auth/me') return { id: 1, role: 'ADMIN', approved: true, employeeNameSet: true }
    if (path === '/warehouses') return []
    if (path === '/auth/preferences') return { weightUnit: 'JIN' }
    assert.equal(path, '/admin/branding')
    assert.equal(method, 'PUT')
    assert.deepEqual(body, update)
    return saved
  })
  await tick()
  assert.equal(component.brandingReady, true)
  const api = globalThis.pcWorkbenchAppApi
  globalThis.pcWorkbenchAppApi = (path, ...args) => path === '/branding'
    ? new Promise(resolve => { resolveRefresh = resolve }) : api(path, ...args)
  const refresh = component.refreshBranding()
  await component.saveBranding(update)
  assert.deepEqual(component.branding, saved)
  resolveRefresh({ name: '小满库存助手', logoUrl: null })
  await refresh
  assert.equal(component.logo, saved.logoUrl)
  assert.equal(document.title, '海味馆 · 仓储工作台')
})

test('admin tab navigation fetches only destination-specific endpoints and checks fresh stock for operations', async t => {
  const requests = []
  let holdSlots
  let account = { id: 1, displayName: '管理员', role: 'ADMIN', approved: true, employeeNameSet: true, warehouseIds: [1, 2] }
  const component = mountWorkspace(t, '/admin?warehouse=2', async path => {
    requests.push(path)
    if (path === '/branding') return { name: '小满库存助手', logoUrl: null }
    if (path === '/auth/me') return { ...account }
    if (path === '/warehouses') return [{ id: 1, name: '零食仓库', type: 'GENERAL' }, { id: 2, name: '鱼胶仓库', type: 'FISH_MAW' }]
      .filter(w => account.warehouseIds.includes(w.id))
    if (path === '/auth/preferences') return { weightUnit: 'JIN' }
    if (path === '/reports/summary') return { zone: 'Asia/Shanghai', today: '2026-12-06', products: 2, occupiedSlots: 1, slots: 4, lowStock: 1, units: [{ unit: '斤', quantity: 10, inbound: 2, outbound: 1 }] }
    if (path === '/products') return [{ id: 1, sku: 'P1', name: '白花 · 10头', variety: '白花', headCount: 10, unit: '斤', quantity: 10, active: true }]
    if (path === '/shelves') return [{ id: 1, code: 'YJ01', name: '一号架', layerCount: 2 }]
    if (path === '/slots') {
      if (holdSlots) await new Promise(resolve => { holdSlots = resolve })
      return [{ id: 10, shelfId: 1, code: 'YJ01-01-01', productId: 1, productName: '白花 · 10头', unit: '斤', quantity: 10, active: true, productActive: true }]
    }
    if (path === '/stock/context') return { zone: 'Asia/Shanghai', today: '2026-12-06', locations: [], historyProducts: [], historySlots: [], historyOperators: [] }
    assert.fail('Unexpected request: ' + path)
  })
  await tick()
  assert.equal(component.workspaceReady, true)
  assert.equal(component.page, 'dashboard')

  requests.length = 0
  component.openLowStock()
  await tick()
  assert.equal(component.page, 'inventory')
  assert.equal(component.lowStockRequest, 1)
  assert.deepEqual(requests, ['/auth/me', '/products', '/shelves', '/slots'])

  requests.length = 0
  holdSlots = true
  component.navigate('operations')
  await tick()
  assert.equal(component.page, 'operations')
  assert.equal(component.checkingStock, true)
  holdSlots()
  holdSlots = null
  await tick()
  assert.equal(component.checkingStock, false)
  assert.deepEqual(requests, ['/auth/me', '/products', '/slots'])

  requests.length = 0
  component.openHistory('YJ01-01-01')
  await tick()
  assert.equal(component.page, 'history')
  assert.equal(component.historySlot, 'YJ01-01-01')
  assert.equal(component.historyRequest, 1)
  assert.deepEqual(requests, ['/auth/me', '/stock/context'])

  requests.length = 0
  component.navigate('dashboard')
  await tick()
  assert.equal(component.page, 'dashboard')
  assert.equal(component.historySlot, '')
  assert.deepEqual(requests, ['/auth/me', '/reports/summary'])

  // Browser back/forward within the same warehouse keeps workspaceReady instead of clearing state
  requests.length = 0
  globalThis.location = new URL('/admin/history?warehouse=2', 'http://localhost')
  await component.locationChanged()
  assert.equal(component.workspaceReady, true)
  assert.equal(component.page, 'history')
  assert.deepEqual(requests, ['/auth/me', '/stock/context'])

  // Revoking warehouse access on /auth/me clears workspace and switches to remaining warehouse
  account = { ...account, warehouseIds: [1] }
  requests.length = 0
  component.navigate('dashboard')
  await tick()
  assert.equal(component.warehouseId, 1)
  assert.equal(globalThis.pcWorkbenchWarehouse, 1)
  assert.ok(requests.includes('/warehouses'))
})

test('operator tab navigation refreshes context and slots with one stock request, and role downgrade resets workspace', async t => {
  const requests = []
  let qty = 5
  const component = mountWorkspace(t, '/admin?warehouse=2', async path => {
    requests.push(path)
    if (path === '/branding') return { name: '小满库存助手', logoUrl: null }
    if (path === '/auth/me') return { id: 2, displayName: '员工', role: 'OPERATOR', approved: true, employeeNameSet: true, warehouseIds: [2] }
    if (path === '/warehouses') return [{ id: 2, name: '鱼胶仓库', type: 'FISH_MAW' }]
    if (path === '/auth/preferences') return { weightUnit: 'JIN' }
    if (path === '/stock/context') return {
      zone: 'Asia/Shanghai', today: '2026-12-06',
      locations: [{ id: 10, code: 'YJ01-01-01', productId: 1, quantity: qty, unit: '斤', active: true, productActive: true }],
      historyProducts: [], historySlots: [], historyOperators: [],
    }
    assert.fail('Unexpected request: ' + path)
  })
  await tick()
  assert.equal(component.workspaceReady, true)
  assert.equal(component.slots[0].quantity, 5)

  requests.length = 0
  qty = 9
  component.navigate('operations')
  await tick()
  assert.deepEqual(requests, ['/auth/me', '/stock/context'])
  assert.equal(component.slots[0].quantity, 9)

  requests.length = 0
  qty = 12
  component.navigate('history')
  await tick()
  assert.deepEqual(requests, ['/auth/me', '/stock/context'])
  assert.equal(component.slots[0].quantity, 12)
})

// 2. Dashboard.vue: 7/30 day reports, unit ranking, and KeepAlive background refresh
const dashboardApi = moduleUrl(`export const api = (...args) => globalThis.pcDashboardApi(...args)
export const errorMessage = error => error.message
${paramsHelper}`)
const dashboardSource = read('components/Dashboard.vue').replace('</script>', `defineExpose({ days, unit, range, report, totals, recent, error, loadReport });\n</script>`)
const { default: Dashboard } = await import(moduleUrl(compileScript(parse(dashboardSource).descriptor, { id: 'pc-dashboard-test' }).content, {
  '../api': dashboardApi, '../model': model, '../weight': weight, '../features': moduleUrl('export const showTransfers = false'),
  './TrendChart.vue': stub, './AppSelect.vue': stub, 'lucide-vue-next': lucide,
}))
Dashboard.render = () => null

test('dashboard computes 7/30 day totals, ranks top 5 outbound per unit and keeps data visible across KeepAlive reactivation', async t => {
  const requests = []
  let holdTrend
  let trendRows = [{ date: '2026-12-06', inbound: 6, outbound: 2.5 }]
  globalThis.pcDashboardApi = async path => {
    requests.push(path)
    if (path.startsWith('/reports/trend')) {
      if (holdTrend) await new Promise(resolve => { holdTrend = resolve })
      return trendRows
    }
    if (path.startsWith('/reports/products')) {
      return [
        { id: 1, name: 'A', unit: '斤', outbound: 3, quantity: 10 },
        { id: 2, name: 'B', unit: '斤', outbound: 8, quantity: 4 },
        { id: 3, name: 'C', unit: '斤', outbound: 0, quantity: 9 },
        { id: 4, name: 'D', unit: '包', outbound: 99, quantity: 1 },
        { id: 5, name: 'E', unit: '斤', outbound: 5, quantity: 2 },
        { id: 6, name: 'F', unit: '斤', outbound: 4, quantity: 1 },
        { id: 7, name: 'G', unit: '斤', outbound: 2, quantity: 1 },
        { id: 8, name: 'H', unit: '斤', outbound: 1, quantity: 1 },
      ]
    }
    if (path.startsWith('/stock/movements')) return { rows: [{ id: 1, type: 'IN', product: 'A', slot: 'S1', quantity: 2, beforeQty: 0, afterQty: 2, unit: '斤', operator: '管理员', createdAt: 0 }], more: false }
    assert.fail('Unexpected path: ' + path)
  }
  const active = ref(true)
  let dash
  const summary = {
    today: '2026-12-06', zone: 'Asia/Shanghai', products: 8, occupiedSlots: 4, slots: 6, lowStock: 1,
    units: [{ unit: '斤', quantity: 20, inbound: 6, outbound: 2.5 }, { unit: '包', quantity: 1, inbound: 0, outbound: 0 }],
  }
  const app = renderer.createApp({
    render: () => h(KeepAlive, null, {
      default: () => active.value ? h(Dashboard, {
        ref: value => { if (value) dash = value },
        summary, restricted: false, today: '2026-12-06', zone: 'Asia/Shanghai', mobile: false,
        warehouse: { id: 2, name: '鱼胶仓库', type: 'FISH_MAW' },
      }) : null,
    }),
  })
  app.mount({})
  t.after(() => { app.unmount(); delete globalThis.pcDashboardApi })
  await tick()
  assert.deepEqual(dash.range, { from: '2026-11-30', to: '2026-12-06' })
  assert.deepEqual(dash.report.ranked.map(r => r.id), [2, 5, 6, 1, 7])
  assert.deepEqual(dash.totals, [['入库合计', '6 斤'], ['出库合计', '2.5 斤'], ['净入库', '+3.5 斤']])
  assert.equal(dash.recent.length, 1)

  // Switch to 30 days
  dash.days = 30
  await nextTick()
  await tick()
  assert.deepEqual(dash.range, { from: '2026-11-07', to: '2026-12-06' })
  assert.ok(requests.some(path => path.includes('from=2026-11-07') && path.includes('to=2026-12-06')))

  // Deactivate and reactivate while trend request is slow: 30-day report stays visible without clearing
  active.value = false
  await nextTick()
  holdTrend = true
  trendRows = [{ date: '2026-12-06', inbound: 9, outbound: 1 }]
  active.value = true
  await nextTick()
  assert.equal(dash.days, 30)
  assert.ok(dash.report, 'report remains visible while refreshing in background')
  assert.deepEqual(dash.totals, [['入库合计', '6 斤'], ['出库合计', '2.5 斤'], ['净入库', '+3.5 斤']])
  holdTrend()
  holdTrend = null
  await tick()
  assert.deepEqual(dash.totals, [['入库合计', '9 斤'], ['出库合计', '1 斤'], ['净入库', '+8 斤']])
})

// 3. CatalogView.vue: fish variety filter, numeric sorting, and lowStockRequest jump
const catalogApi = moduleUrl(`export class ApiError extends Error {}; export const api = async () => []; export const errorMessage = e => e.message`)
const catalogSource = read('components/CatalogView.vue').replace('</script>', `defineExpose({
  variety, varieties, sortField, descending, sortBy, filteredProducts, filteredSlots, inventoryMode, lowOnly, search, expanded,
});\n</script>`)
const { default: CatalogView } = await import(moduleUrl(compileScript(parse(catalogSource).descriptor, { id: 'pc-catalog-test' }).content, {
  '../model': model, '../api': catalogApi, '../weight': weight,
  './FishShelfBoard.vue': stub, './LabelPrinter.vue': stub, './AppSelect.vue': stub, './WeightInput.vue': stub, 'lucide-vue-next': lucide,
}))
CatalogView.render = () => null

test('fish catalog filters by variety across all head counts, sorts numerically and handles low-stock jumps', async t => {
  const products = ref([
    { id: 1, sku: 'S1', name: '南澳本港白花 · 10头', variety: '南澳本港白花', headCount: 10, unit: '斤', quantity: 2.5, warningLevel: 3, active: true },
    { id: 2, sku: 'S2', name: '南澳本港白花 · 8.5头', variety: '南澳本港白花', headCount: 8.5, unit: '斤', quantity: 0.9, warningLevel: 1, active: true },
    { id: 3, sku: 'S3', name: '金钱鳘 · 2头', variety: '金钱鳘', headCount: 2, unit: '斤', quantity: 3.2, warningLevel: 1, active: true },
    { id: 4, sku: 'S4', name: '南澳本港白花 · 33.5头', variety: '南澳本港白花', headCount: 33.5, unit: '斤', quantity: 1.5, warningLevel: 5, active: true },
  ])
  const slots = [
    { id: 10, shelfId: 1, code: 'YJ01-01-01', productId: 3, productName: '金钱鳘 · 2头', variety: '金钱鳘', headCount: 2, quantity: 3.2, active: true },
  ]
  const lowStockRequest = ref(0)
  let view
  const app = renderer.createApp({
    render: () => h(CatalogView, {
      ref: value => { view = value }, page: 'inventory', lowStockRequest: lowStockRequest.value,
      products: products.value, shelves: [{ id: 1, code: 'YJ01', name: '一号架' }], slots,
      user: { role: 'ADMIN' }, mobile: false, warehouse: { id: 2, type: 'FISH_MAW' },
    }),
  })
  app.mount({})
  t.after(() => app.unmount())

  view.inventoryMode = 'product'
  await nextTick()
  assert.deepEqual(view.varieties, ['金钱鳘', '南澳本港白花'])

  // Filter by variety: returns all head counts of that variety sorted by head count under name sort
  view.variety = '南澳本港白花'
  await nextTick()
  assert.deepEqual(view.filteredProducts.map(p => p.id), [2, 1, 4])

  // Variety filter does not leak into slot mode
  view.inventoryMode = 'slot'
  await nextTick()
  assert.deepEqual(view.filteredSlots.map(s => s.id), [10])

  // Back to product mode: sort by quantity (first click = descending, second = ascending) using real numeric weight
  view.inventoryMode = 'product'
  view.variety = ''
  view.sortBy('quantity')
  await nextTick()
  assert.equal(view.descending, true)
  assert.deepEqual(view.filteredProducts.map(p => p.id), [3, 1, 4, 2])
  view.sortBy('quantity')
  await nextTick()
  assert.equal(view.descending, false)
  assert.deepEqual(view.filteredProducts.map(p => p.id), [2, 4, 1, 3])

  // Sort by numeric headCount (2 < 8.5 < 10 < 33.5, not lexicographical)
  view.sortBy('headCount')
  await nextTick()
  assert.equal(view.descending, false)
  assert.deepEqual(view.filteredProducts.map(p => p.id), [3, 2, 1, 4])

  // Low-stock jump switches to product mode, enables lowOnly, and clears stale variety/search/expanded
  view.inventoryMode = 'slot'
  view.variety = '南澳本港白花'
  view.search = '金钱'
  view.expanded = 1
  lowStockRequest.value++
  await nextTick()
  assert.equal(view.inventoryMode, 'product')
  assert.equal(view.lowOnly, true)
  assert.equal(view.variety, '')
  assert.equal(view.search, '')
  assert.equal(view.expanded, null)
  assert.deepEqual(view.filteredProducts.map(p => p.id), [2, 1, 4])

  // If selected variety disappears after refresh, variety resets to ''
  view.lowOnly = false
  view.variety = '金钱鳘'
  await nextTick()
  products.value = products.value.filter(p => p.variety !== '金钱鳘')
  await nextTick()
  assert.equal(view.variety, '')
})

// 4. StockForm.vue: checkingStock guard and rebound/deleted slot reset
const stockApi = moduleUrl(`export class ApiError extends Error {}; export const api = (...args) => globalThis.pcStockApi(...args); export const errorMessage = e => e.message`)
const stockSource = read('components/StockForm.vue').replace('</script>', `defineExpose({
  mode, source, quantity, pieceCount, note, validation, canSubmit, error, submit, operations,
});\n</script>`)
const { default: StockForm } = await import(moduleUrl(compileScript(parse(stockSource).descriptor, { id: 'pc-stock-test' }).content, {
  '../model': model, '../api': stockApi, '../weight': weight, '../features': moduleUrl('export const showTransfers = false'),
  './AppSelect.vue': stub, './WeightInput.vue': stub, 'lucide-vue-next': lucide,
}))
StockForm.render = () => null

test('operations checkingStock blocks submit, and rebound or deleted slots clear drafts', async t => {
  const slots = ref([
    { id: 1, shelfCode: 'S1', layerNo: 1, cellNo: 1, code: 'S1-01-01', productId: 10, productName: '白花 · 10头', unit: '斤', quantity: 5, pieceCount: 10, active: true, productActive: true },
    { id: 2, shelfCode: 'S1', layerNo: 1, cellNo: 2, code: 'S1-01-02', productId: 11, productName: '白花 · 20头', unit: '斤', quantity: 0, pieceCount: 0, active: true, productActive: true },
  ])
  const checkingStock = ref(true)
  let submitted = 0
  globalThis.pcStockApi = async () => { submitted++; return { documentNo: 'DOC', changes: [] } }
  let form
  const app = renderer.createApp({
    render: () => h(StockForm, {
      ref: value => { form = value }, slots: slots.value, products: [], mobile: false,
      appName: '测试商家', initialMode: 'IN', token: null, warehouse: { id: 2, type: 'FISH_MAW' }, checkingStock: checkingStock.value,
    }),
  })
  app.mount({})
  t.after(() => { app.unmount(); delete globalThis.pcStockApi })

  form.operations('OUT')
  await nextTick()

  // checkingStock blocks submission while keeping draft input
  form.source = 1
  form.quantity = 4
  form.pieceCount = 2
  form.note = '保留备注'
  await nextTick()
  assert.equal(form.canSubmit, true)
  await form.submit()
  assert.equal(submitted, 0)

  // Updating balance on the same product keeps draft and re-validates against lower stock
  checkingStock.value = false
  slots.value = [{ ...slots.value[0], quantity: 3 }, slots.value[1]]
  await nextTick()
  assert.equal(form.source, 1)
  assert.equal(form.note, '保留备注')
  assert.match(form.validation, /最多为/)

  // Rebinding the selected slot to a different product clears draft and shows an error
  slots.value = [{ ...slots.value[0], productId: 99, productName: '新规格' }, slots.value[1]]
  await nextTick()
  assert.equal(form.source, '')
  assert.equal(form.quantity, '')
  assert.equal(form.pieceCount, '')
  assert.equal(form.note, '')
  assert.match(form.error, /原库位或绑定商品已变更/)

  // Deleting a selected slot also clears draft and shows an error
  form.error = ''
  form.source = 2
  form.note = '待删除格子备注'
  await nextTick()
  slots.value = [slots.value[0]]
  await nextTick()
  assert.equal(form.source, '')
  assert.equal(form.note, '')
  assert.match(form.error, /原库位或绑定商品已变更/)
})

// 5. History.vue: KeepAlive background refresh, repeated same-slot request, and today rollover
const historyApi = moduleUrl(`export const api = (...args) => globalThis.pcHistoryApi(...args)
export const errorMessage = error => error.message
${paramsHelper}`)
const historySource = read('components/History.vue').replace('</script>', `defineExpose({ form, applied, page, loading, movements, paginate, apply });\n</script>`)
const { default: History } = await import(moduleUrl(compileScript(parse(historySource).descriptor, { id: 'pc-history-test' }).content, {
  '../api': historyApi, '../model': model, '../weight': weight, '../features': moduleUrl('export const showTransfers = false'),
  './FishSpecFilter.vue': stub, './AppSelect.vue': stub, './DateInput.vue': stub, 'lucide-vue-next': lucide,
}))
History.render = () => null

test('history defaults to 7 days ago through today, keeps page 2 across KeepAlive reactivation, rolls untouched dates and reapplies repeated slot jumps', async t => {
  let hold
  let qty = 5
  const requested = []
  globalThis.pcHistoryApi = async path => {
    requested.push(path)
    if (hold) await new Promise(resolve => { hold = resolve })
    return { rows: [{ id: 1, quantity: qty }], more: true }
  }
  const active = ref(true)
  const today = ref('2026-12-06')
  const initialSlot = ref('')
  const historyRequest = ref(0)
  let hist
  const app = renderer.createApp({
    render: () => h(KeepAlive, null, {
      default: () => active.value ? h(History, {
        ref: value => { if (value) hist = value },
        zone: 'Asia/Shanghai', today: today.value, mobile: false, ownOnly: false,
        initialSlot: initialSlot.value, historyRequest: historyRequest.value,
        products: [], slots: [{ id: 10, code: 'YJ01-01-01', active: true }], operators: [],
        warehouse: { id: 2, type: 'FISH_MAW' },
      }) : null,
    }),
  })
  app.mount({})
  t.after(() => { app.unmount(); delete globalThis.pcHistoryApi })
  await tick()
  assert.equal(hist.applied.from, '2026-11-29')
  assert.equal(hist.applied.to, '2026-12-06')
  hist.paginate(1)
  await tick()
  assert.equal(hist.page, 2)

  // Deactivate and reactivate with slow response: page 2 stays visible with loading=false
  active.value = false
  await nextTick()
  hold = true
  qty = 11
  active.value = true
  await nextTick()
  assert.equal(hist.loading, false)
  assert.equal(hist.page, 2)
  assert.equal(hist.movements[0].quantity, 5)
  hold()
  hold = null
  await tick()
  assert.equal(hist.movements[0].quantity, 11)
  assert.ok(requested.at(-1).includes('page=2'))

  // Rolling today to the next day updates untouched default range (7 days ago through today)
  today.value = '2026-12-07'
  await nextTick()
  await tick()
  assert.equal(hist.applied.from, '2026-11-30')
  assert.equal(hist.applied.to, '2026-12-07')

  // Opening the same slot twice via historyRequest reapplies the slot filter even if user cleared it
  initialSlot.value = 'YJ01-01-01'
  historyRequest.value = 1
  await nextTick()
  await tick()
  assert.equal(hist.form.slotId, 10)
  hist.form.slotId = ''
  hist.apply()
  await tick()
  assert.equal(hist.form.slotId, '')
  historyRequest.value = 2
  await nextTick()
  await tick()
  assert.equal(hist.form.slotId, 10)
})

// 6. DemoWarehouse.vue: read-only demo products and shelves
const demoApi = moduleUrl(`export const api = (...args) => globalThis.pcDemoApi(...args); export const errorMessage = e => e.message`)
const demoSource = read('components/DemoWarehouse.vue').replace('</script>', `defineExpose({ demo, view, racks, error, load });\n</script>`)
const { default: DemoWarehouse } = await import(moduleUrl(compileScript(parse(demoSource).descriptor, { id: 'pc-demo-test' }).content, {
  '../api': demoApi,
}))
DemoWarehouse.render = () => null

test('demo warehouse loads read-only sample endpoint and groups slots by shelf with retry on error', async t => {
  let fail = true
  const paths = []
  globalThis.pcDemoApi = async path => {
    paths.push(path)
    if (fail) throw new Error('demo unavailable')
    return {
      warehouse: { id: 3, name: '零食演示仓库', type: 'GENERAL' },
      products: [{ id: 1, name: '海盐薯片', quantity: 48, unit: '袋', warningLevel: 10 }],
      shelves: [{ id: 1, code: 'A01', name: '一号货架', layerCount: 2 }],
      slots: [{ id: 1, shelfId: 1, layerNo: 1, productId: 1, productName: '海盐薯片', quantity: 48, unit: '袋' }],
    }
  }
  let view
  const app = renderer.createApp({ render: () => h(DemoWarehouse, { ref: value => { view = value } }) })
  app.mount({})
  t.after(() => { app.unmount(); delete globalThis.pcDemoApi })
  await tick()
  assert.equal(view.error, 'demo unavailable')
  assert.equal(paths[0], '/auth/wechat/demo-warehouse')
  fail = false
  await view.load()
  assert.equal(view.error, '')
  assert.equal(view.demo.products.length, 1)
  assert.equal(view.racks.length, 1)
  assert.equal(view.racks[0].slots.length, 1)
})
