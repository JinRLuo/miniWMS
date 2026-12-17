<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, provide, ref } from 'vue'
import { Archive, ArrowDownUp, BarChart3, Boxes, Building2, ChevronRight, ClipboardList, LayoutDashboard, LogOut, Palette, ScanLine, Settings as SettingsIcon, Warehouse, Users as UserIcon } from 'lucide-vue-next'
import { api, ApiError, errorMessage, setWarehouse } from './api'
import { storageTypeLabel, warehouseStorageType, type Account, type Product, type ProductChoice, type Shelf, type Slot, type SlotChoice, type OperatorChoice, type StockWorkspace, type Summary, type Warehouse as WarehouseInfo } from './model'
import DemoWarehouse from './components/DemoWarehouse.vue'
import Dashboard from './components/Dashboard.vue'
import StockForm from './components/StockForm.vue'
import CatalogView from './components/CatalogView.vue'
import History from './components/History.vue'
import Reports from './components/Reports.vue'
import Users from './components/Users.vue'
import WarehousesView from './components/Warehouses.vue'
import BrandingSettings from './components/BrandingSettings.vue'
import { useBranding } from './branding'
import Settings from './components/Settings.vue'
import WeChatLogin from './components/WeChatLogin.vue'
import EmployeeName from './components/EmployeeName.vue'
import AppSelect from './components/AppSelect.vue'
import { weightUnitKey, type Preferences } from './weight'
import { showTransfers } from './features'

const { branding, brandingReady, brandingError, logo, logoFailed, refreshBranding, saveBranding } = useBranding()
const warehouses = ref<WarehouseInfo[]>([])
const warehouseAccessLoaded = ref(false)
const warehouseId = ref(2)
const warehouse = computed(() => warehouses.value.find(w => w.id === warehouseId.value) ?? { id: 2, name: '鱼胶仓库', type: 'FISH_MAW' as const, defaultStorageType: 'GRID_RACK' as const })
const warehouseOptions = computed(() => warehouses.value.map(w => ({
  value: w.id,
  label: w.name,
  description: storageTypeLabel[warehouseStorageType(w)] + ' · ' + ((w.dashboardUnit ?? (w.type === 'FISH_MAW' ? 'WEIGHT' : 'COUNT')) === 'WEIGHT' ? (preferences.value.weightUnit === 'GRAM' ? '克/千克' : '斤') : '按件数'),
})))
const fish = computed(() => warehouse.value.type === 'FISH_MAW')

const navItems = [
  { id: 'dashboard', name: '工作台', icon: LayoutDashboard },
  { id: 'products', name: '商品管理', icon: Boxes },
  { id: 'shelves', name: '货架管理', icon: Warehouse },
  { id: 'inventory', name: '库存查询', icon: Archive },
  { id: 'operations', name: '库存操作', icon: ArrowDownUp },
  { id: 'history', name: '出入库记录', icon: ClipboardList },
  { id: 'reports', name: '统计报表', icon: BarChart3 },
  { id: 'warehouses', name: '仓库管理', icon: Building2 },
  { id: 'users', name: '账号管理', icon: UserIcon },
  { id: 'branding', name: '软件设置', icon: Palette },
  { id: 'settings', name: '个人设置', icon: SettingsIcon },
]
const mobileItems = ['dashboard', 'operations', 'inventory', 'history', 'settings'].map(id => navItems.find(item => item.id === id)!)
const mobile = ref(false)
const page = ref('dashboard')
const token = ref<string | null>(null)
const preset = ref<'IN' | 'OUT' | 'TRANSFER'>('IN')
const operationKey = ref(0)
const initialSlotId = ref<number | null>(null)
const historySlot = ref('')
const historyRequest = ref(0)
const lowStockRequest = ref(0)
const scrollPositions = new Map<string, number>()
const checkingStock = ref(false)
let navigationVersion = 0
const user = ref<Account>()
const preferences = ref<Preferences>({ weightUnit: 'JIN' })
provide(weightUnitKey, computed(() => preferences.value.weightUnit))
const summary = ref<Summary>()
const workspaceReady = ref(false)
const workspaceInfo = ref({ zone: 'Asia/Shanghai', today: '' })
const historyProducts = ref<ProductChoice[]>([])
const historySlots = ref<SlotChoice[]>([])
const historyOperators = ref<OperatorChoice[]>([])
const products = ref<Product[]>([])
const shelves = ref<Shelf[]>([])
const slots = ref<Slot[]>([])
const opening = ref(true)
const busy = ref(false)
const error = ref('')
const dataError = ref('')
const stockLocked = ref(false)
const stockNeedsRefresh = ref(false)
let loadVersion = 0
let recoveringAccess = false

const title = computed(() => fish.value && page.value === 'products' ? '鱼胶规格' : navItems.find(item => item.id === page.value)?.name ?? '工作台')
const isAdmin = computed(() => user.value?.role === 'ADMIN')
const operatorPages = new Set(['dashboard', 'operations', 'history', 'settings'])
const globalPages = new Set(['settings', 'users', 'warehouses', 'branding'])
const allowedPage = (id: string) => (isAdmin.value || operatorPages.has(id)) &&
  (!warehouseAccessLoaded.value || warehouses.value.length > 0 || globalPages.has(id))
const navigation = computed(() => navItems.filter(item => allowedPage(item.id)))
const mobileNavigation = computed(() => mobileItems.filter(item => allowedPage(item.id)))

function readLocation() {
  const currentUrl = new URL(location.href)
  const selected = Number(currentUrl.searchParams.get('warehouse') || localStorage.getItem('wms:warehouse') || 2)
  warehouseId.value = Number.isSafeInteger(selected) && selected > 0 && (!warehouses.value.length || warehouses.value.some(w => w.id === selected))
    ? selected : (warehouses.value.find(w => w.type === 'FISH_MAW') ?? warehouses.value[0])?.id ?? 2
  setWarehouse(warehouseId.value)
  localStorage.setItem('wms:warehouse', String(warehouseId.value))
  if (currentUrl.searchParams.has('warehouse') && currentUrl.searchParams.get('warehouse') !== String(warehouseId.value)) {
    currentUrl.searchParams.set('warehouse', String(warehouseId.value))
    history.replaceState({}, '', currentUrl.pathname + currentUrl.search + currentUrl.hash)
  }
  const parts = location.pathname.split('/').filter(Boolean)
  mobile.value = parts[0] === 'm' || (parts.length === 0 && matchMedia('(max-width: 760px)').matches)
  token.value = mobile.value && parts[1] === 'slot' ? parts[2] || null : null
  const requested = token.value ? 'operations' : parts[1] || 'dashboard'
  const options = mobile.value ? mobileNavigation.value : navigation.value
  page.value = options.some(item => item.id === requested) || (!user.value && !mobile.value && navItems.some(item => item.id === requested))
    ? requested : 'dashboard'
  if (user.value && requested !== page.value && navItems.some(item => item.id === requested))
    history.replaceState({}, '', url(page.value))
  if (page.value !== 'history') historySlot.value = ''
}
function url(next: string) {
  const base = mobile.value ? '/m' : '/admin'
  return (next === 'dashboard' ? base : base + '/' + next) + '?warehouse=' + warehouseId.value
}
function openLowStock() {
  lowStockRequest.value++
  scrollPositions.delete('inventory')
  navigate('inventory')
}
async function refreshDestination() {
  if (!workspaceReady.value || !['dashboard', 'inventory', 'operations', 'history'].includes(page.value)) return
  const version = ++navigationVersion
  const revision = loadVersion
  const destination = page.value
  checkingStock.value = destination === 'operations'
  try {
    const account = await api<Account>('/auth/me')
    if (version !== navigationVersion || !user.value) return
    const revokedWarehouse = Array.isArray(account.warehouseIds) && !account.warehouseIds.includes(warehouseId.value)
    if (account.id !== user.value.id || account.role !== user.value.role || !account.approved || !account.employeeNameSet || revokedWarehouse) {
      clearWorkspace()
      user.value = account
      warehouses.value = []
      warehouseAccessLoaded.value = false
      readLocation()
      await prepareWarehouse()
      return
    }
    user.value = account
    if (stockNeedsRefresh.value) {
      await refresh()
      return
    }
    if (revision !== loadVersion) return
    // Fetch only the data needed by the active destination instead of reloading the entire workspace.
    if (destination === 'dashboard' && isAdmin.value) {
      const next = await api<Summary>('/reports/summary')
      if (version !== navigationVersion || revision !== loadVersion) return
      summary.value = next
      workspaceInfo.value = { today: next.today, zone: next.zone }
    } else if (destination === 'operations' && isAdmin.value) {
      const [nextProducts, nextSlots] = await Promise.all([api<Product[]>('/products'), api<Slot[]>('/slots')])
      if (version !== navigationVersion || revision !== loadVersion) return
      products.value = nextProducts
      slots.value = nextSlots
    } else if (destination === 'inventory' && isAdmin.value) {
      const [nextProducts, nextShelves, nextSlots] = await Promise.all([
        api<Product[]>('/products'), api<Shelf[]>('/shelves'), api<Slot[]>('/slots'),
      ])
      if (version !== navigationVersion || revision !== loadVersion) return
      products.value = nextProducts
      shelves.value = nextShelves
      slots.value = nextSlots
    } else {
      const context = await api<StockWorkspace>('/stock/context')
      if (version !== navigationVersion || revision !== loadVersion) return
      if (!isAdmin.value) slots.value = context.locations
      updateContext(context)
    }
    dataError.value = ''
  } catch (e) { if (version === navigationVersion) dataError.value = errorMessage(e) }
  finally { if (version === navigationVersion) checkingStock.value = false }
}
function restoreScroll() {
  const top = scrollPositions.get(page.value) ?? 0
  void nextTick(() => window.scrollTo(0, top))
}
function navigate(next: string) {
  if (!(mobile.value ? mobileNavigation.value : navigation.value).some(item => item.id === next)) return
  if (page.value === next && !token.value) return
  scrollPositions.set(page.value, window.scrollY)
  if (next !== 'history') historySlot.value = ''
  if (next === 'operations') { preset.value = 'IN'; initialSlotId.value = null }
  history.pushState({}, '', url(next))
  readLocation()
  restoreScroll()
  void refreshDestination()
}
async function switchWarehouse(id: number) {
  if (id === warehouseId.value || !warehouses.value.some(w => w.id === id)) return
  if (stockLocked.value) { dataError.value = '请先确认当前出入库结果，再切换仓库。'; return }
  warehouseId.value = id
  localStorage.setItem('wms:warehouse', String(id))
  setWarehouse(id)
  token.value = null
  history.pushState({}, '', url('dashboard'))
  page.value = 'dashboard'
  clearWorkspace()
  await refresh()
}
async function prepareWarehouse() {
  if (!user.value || !user.value.employeeNameSet || user.value.approved === false) return
  const [available, settings] = await Promise.all([api<WarehouseInfo[]>('/warehouses'), api<Preferences>('/auth/preferences')])
  warehouses.value = available
  warehouseAccessLoaded.value = true
  preferences.value = settings
  if (!available.length) {
    clearWorkspace()
    return
  }
  if (!available.some(w => w.id === warehouseId.value)) {
    warehouseId.value = (available.find(w => w.type === 'FISH_MAW') ?? available[0]).id
    setWarehouse(warehouseId.value)
    localStorage.setItem('wms:warehouse', String(warehouseId.value))
    history.replaceState({}, '', url(page.value))
  }
  let qrError = ''
  if (token.value) {
    let slot: Slot | undefined
    try { slot = await api<Slot>('/slots/resolve/' + token.value) }
    catch (e) {
      if (!(e instanceof ApiError) || e.code !== 'WAREHOUSE_FORBIDDEN') throw e
      qrError = e.message
      token.value = null
      history.replaceState({}, '', url('operations'))
    }
    if (slot) {
      if (warehouses.value.some(w => w.id === slot.warehouseId)) {
        warehouseId.value = slot.warehouseId
        setWarehouse(slot.warehouseId)
        localStorage.setItem('wms:warehouse', String(slot.warehouseId))
      } else {
        token.value = null
        history.replaceState({}, '', url('operations'))
        qrError = '该二维码对应的仓库不可用，请选择可用仓库。'
      }
    }
  }
  await refresh()
  if (qrError) dataError.value = qrError
}
async function locationChanged() {
  const previousWarehouse = warehouseId.value
  const previousPage = page.value
  scrollPositions.set(page.value, window.scrollY)
  readLocation()
  if (stockLocked.value && previousWarehouse !== warehouseId.value) {
    warehouseId.value = previousWarehouse
    history.replaceState({}, '', url(previousPage))
    readLocation()
    dataError.value = '请先确认当前出入库结果，再切换仓库。'
    return
  }
  if (previousWarehouse === warehouseId.value && workspaceReady.value && !token.value) {
    restoreScroll()
    await refreshDestination()
    return
  }
  clearWorkspace()
  try { await prepareWarehouse() } catch (e) { dataError.value = errorMessage(e) }
}
async function retryData() {
  if (stockNeedsRefresh.value && workspaceReady.value) {
    dataError.value = ''
    await refresh()
    return
  }
  try { await prepareWarehouse() }
  catch (e) { dataError.value = errorMessage(e) }
}
function action(mode: typeof preset.value) {
  if (mode === 'TRANSFER' && !showTransfers) return
  if (stockLocked.value) { navigate('operations'); return }
  scrollPositions.delete('operations')
  initialSlotId.value = null
  navigate('operations')
  preset.value = mode
  operationKey.value++
}
function openStock(slotId: number, mode: 'IN' | 'OUT') {
  if (stockLocked.value) { navigate('operations'); return }
  action(mode)
  initialSlotId.value = slotId
}
function openHistory(slot: string) {
  scrollPositions.delete('history')
  historySlot.value = slot
  historyRequest.value++
  navigate('history')
}
function expired() {
  if (!user.value) return
  clearWorkspace()
  user.value = undefined
  warehouses.value = []; warehouseAccessLoaded.value = false
  preferences.value = { weightUnit: 'JIN' }
  error.value = '登录已过期，请重新登录。'
}
function clearWorkspace() {
  navigationVersion++
  checkingStock.value = false
  stockNeedsRefresh.value = false
  scrollPositions.clear()
  lowStockRequest.value = 0
  historySlot.value = ''
  historyRequest.value = 0
  initialSlotId.value = null
  loadVersion++
  workspaceReady.value = false
  summary.value = undefined
  products.value = []; shelves.value = []; slots.value = []
  historyProducts.value = []; historySlots.value = []; historyOperators.value = []
}
async function warehouseForbidden() {
  if (recoveringAccess) return
  recoveringAccess = true
  clearWorkspace()
  // Drop revoked data immediately; the next load selects a remaining authorized warehouse.
  warehouses.value = []; warehouseAccessLoaded.value = false
  try { await refreshUser(); await retryData() }
  finally { recoveringAccess = false }
}
function accountPending() {
  if (user.value) user.value.approved = false
  clearWorkspace()
}
async function wechatSignedIn(account: Account) {
  user.value = account
  error.value = ''; dataError.value = ''
  readLocation()
  try { await prepareWarehouse() } catch (e) { dataError.value = errorMessage(e) }
}
async function refreshApproval() {
  busy.value = true; dataError.value = ''
  try { await refreshUser(); if (user.value?.approved) { readLocation(); await prepareWarehouse() } }
  catch (e) { dataError.value = errorMessage(e) }
  finally { busy.value = false }
}
async function refreshAfterStockSave() {
  stockNeedsRefresh.value = true
  dataError.value = ''
  await refresh()
}
function updateContext(context: StockWorkspace) {
  workspaceInfo.value = { zone: context.zone, today: context.today }
  historyProducts.value = context.historyProducts
  historySlots.value = context.historySlots
  historyOperators.value = context.historyOperators || []
}
async function refresh() {
  if (!user.value) return
  const version = ++loadVersion
  try {
    if (isAdmin.value) {
      const [nextSummary, nextProducts, nextShelves, nextSlots, context] = await Promise.all([
        api<Summary>('/reports/summary'), api<Product[]>('/products'), api<Shelf[]>('/shelves'), api<Slot[]>('/slots'),
        api<StockWorkspace>('/stock/context'),
      ])
      if (loadVersion !== version) return
      summary.value = nextSummary
      products.value = nextProducts; shelves.value = nextShelves; slots.value = nextSlots
      updateContext(context)
    } else {
      const context = await api<StockWorkspace>('/stock/context')
      if (loadVersion !== version) return
      summary.value = undefined
      products.value = []; shelves.value = []; slots.value = context.locations
      updateContext(context)
    }
    workspaceReady.value = true
    stockNeedsRefresh.value = false
    dataError.value = ''
  } catch (e) { if (loadVersion === version) dataError.value = errorMessage(e) }
}
function employeeNameRequired() {
  if (user.value) user.value.employeeNameSet = false
  clearWorkspace()
}
async function employeeNameSaved(account: Account) {
  user.value = account
  dataError.value = ''
  readLocation()
  try { await prepareWarehouse() } catch (e) { dataError.value = errorMessage(e) }
}
async function logout() {
  try { await api('/auth/logout', undefined, 'POST'); expired(); error.value = '' }
  catch (e) { dataError.value = errorMessage(e) }
}
async function refreshUser() {
  try { user.value = await api<Account>('/auth/me') }
  catch (e) { if (e instanceof ApiError && e.status === 401) expired(); else dataError.value = errorMessage(e) }
}
onMounted(async () => {
  readLocation()
  window.addEventListener('popstate', locationChanged)
  window.addEventListener('wms:session-expired', expired)
  window.addEventListener('wms:account-pending', accountPending)
  window.addEventListener('wms:employee-name-required', employeeNameRequired)
  window.addEventListener('wms:warehouse-forbidden', warehouseForbidden)
  try {
    user.value = await api<Account>('/auth/me')
    readLocation()
    await prepareWarehouse()
  } catch (e) {
    if (!(e instanceof ApiError) || e.status !== 401) {
      if (user.value) dataError.value = errorMessage(e)
      else error.value = errorMessage(e)
    }
  }
  finally { opening.value = false }
})
onBeforeUnmount(() => {
  window.removeEventListener('popstate', locationChanged)
  window.removeEventListener('wms:session-expired', expired)
  window.removeEventListener('wms:account-pending', accountPending)
  window.removeEventListener('wms:employee-name-required', employeeNameRequired)
  window.removeEventListener('wms:warehouse-forbidden', warehouseForbidden)
})
</script>

<template>
  <div v-if="opening" class="splash"><span class="brand-icon"><img class="brand-logo" :src="logo" :alt="branding.name" @error="logoFailed"></span><p role="status">正在打开工作台…</p></div>
  <main v-else-if="!user" class="login-page">
    <section class="login-brand">
      <div class="brand"><span class="brand-icon"><img class="brand-logo" :src="logo" :alt="branding.name" @error="logoFailed"></span><strong>{{ branding.name }}</strong></div>
      <div><h1>多仓库存<br>工作台</h1><p>零食、鱼胶，各仓库存清晰有数</p></div>
      <div class="hero-graphic" aria-hidden="true"><i></i><i></i><i></i><i></i><i></i><i></i></div>
    </section>
    <section class="login-form">
      <div class="login-options form-stack">
        <h2>登录仓库</h2>
        <p class="muted">使用微信扫一扫，打开小程序确认登录。</p>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <WeChatLogin @signed-in="wechatSignedIn" />
      </div>
    </section>
  </main>
  <main v-else-if="!user.employeeNameSet" class="onboarding-page">
    <div class="onboarding-card">
      <div class="brand"><span class="brand-icon"><img class="brand-logo" :src="logo" :alt="branding.name" @error="logoFailed"></span><strong>{{ branding.name }}</strong></div>
      <h1>设置员工姓名</h1>
      <p class="muted">首次登录请填写员工姓名，用于显示出入库操作人。</p>
      <EmployeeName :account="user" first-time @saved="employeeNameSaved" />
      <p v-if="dataError" class="error" role="alert">{{ dataError }}</p>
      <button class="text-button" :disabled="busy" @click="logout">退出当前账号</button>
    </div>
  </main>
  <main v-else-if="user.approved === false || (warehouseAccessLoaded && !warehouses.length && !globalPages.has(page))" class="page demo-page">
    <div class="panel dashboard-actions">
      <div><h2>正式仓库授权</h2><p>将账号编号 #{{ user.id }} 告知管理员。获得授权后，刷新即可进入正式仓库。</p></div>
      <div class="toolbar-end">
        <button class="primary" :disabled="busy" @click="refreshApproval">{{ busy ? '刷新中…' : '刷新授权状态' }}</button>
        <a v-if="isAdmin && user.approved" class="text-button" href="/admin/warehouses">管理仓库</a>
        <a v-if="isAdmin && user.approved" class="text-button" href="/admin/users">管理账号授权</a>
        <a v-if="isAdmin && user.approved && !mobile" class="text-button" href="/admin/branding">软件设置</a>
        <button class="text-button" @click="logout">退出当前账号</button>
      </div>
    </div>
    <p v-if="dataError" class="error" role="alert">{{ dataError }}</p>
    <DemoWarehouse />
  </main>
  <div v-else :class="['app-shell', { 'mobile-shell': mobile }]">
    <aside v-if="!mobile" class="sidebar">
      <a class="brand" :title="branding.name" href="/admin" @click.prevent="navigate('dashboard')"><span class="brand-icon"><img class="brand-logo" :src="logo" :alt="branding.name" @error="logoFailed"></span>
        <span><strong>{{ branding.name }}</strong><small>多仓库存管理</small></span></a>
      <div v-if="warehouses.length > 1" class="warehouse-switch">
        <span class="warehouse-switch-label"><Warehouse :size="14" aria-hidden="true" />当前仓库</span>
        <AppSelect :model-value="warehouseId" label="切换仓库" :disabled="stockLocked"
          :options="warehouseOptions" @update:model-value="id => switchWarehouse(id)" />
      </div>
      <nav class="side-nav" aria-label="主导航">
        <a v-for="item in navigation" :key="item.id" :href="url(item.id)" :class="{ active: page === item.id }"
          :aria-current="page === item.id ? 'page' : undefined" @click.prevent="navigate(item.id)"><component :is="item.icon" :size="19" />{{ fish && item.id === 'products' ? '鱼胶规格' : item.name }}</a>
      </nav>
    </aside>
    <div class="workspace">
      <header class="topbar">
        <template v-if="mobile"><a class="brand mobile-brand" :title="branding.name" href="/m" @click.prevent="navigate('dashboard')"><span class="brand-icon"><img class="brand-logo" :src="logo" :alt="branding.name" @error="logoFailed"></span><strong>{{ branding.name }}</strong></a></template>
        <div v-else class="breadcrumb"><span>{{ page === 'branding' ? '系统管理' : warehouses.length ? warehouse.name : '账号管理' }}</span><ChevronRight :size="15" /><strong>{{ title }}</strong></div>
        <div class="profile"><span class="avatar">{{ user.displayName.slice(0, 1) }}</span>
          <span class="profile-name"><strong>{{ user.displayName }}</strong><small>{{ user.role === 'ADMIN' ? '管理员' : '仓库操作员' }}</small></span>
          <button class="icon-button" title="个人设置" aria-label="个人设置" @click="navigate('settings')"><SettingsIcon :size="19" /></button>
          <button class="icon-button" title="退出登录" aria-label="退出登录" @click="logout"><LogOut :size="19" /></button>
        </div>
      </header>
      <main class="page" :key="[user.id, user.role, warehouseId].join(':')">
        <div v-if="mobile && warehouses.length > 1" class="mobile-warehouse-switch">
          <AppSelect :model-value="warehouseId" label="切换仓库" :disabled="stockLocked"
            :options="warehouseOptions" @update:model-value="id => switchWarehouse(id)" />
        </div>
        <h1>{{ title }}</h1>
        <p v-if="dataError && stockNeedsRefresh && workspaceReady && page === 'operations'" class="error" role="alert">
          本笔库存操作已入账，当前库存刷新失败。<button class="text-button" @click="retryData">刷新库存</button>
        </p>
        <p v-else-if="dataError" class="error" role="alert">{{ dataError }} <button class="text-button" @click="retryData">重试</button></p>
        <WarehousesView v-if="page === 'warehouses' && isAdmin" :current-user-id="user.id" :current-warehouse-id="warehouseId" @changed="refreshApproval" @enter="switchWarehouse" />
        <Users v-else-if="page === 'users' && isAdmin" :current-user-id="user.id" @changed="refreshApproval" />
        <template v-else-if="page === 'branding' && isAdmin && !mobile">
          <BrandingSettings v-if="brandingReady" :branding="branding" :logo="logo" :save="saveBranding" />
          <p v-else-if="brandingError" class="error" role="alert">{{ brandingError }} <button class="text-button" @click="refreshBranding">重试</button></p>
          <p v-else class="empty" role="status">正在读取软件设置…</p>
        </template>
        <Settings v-else-if="page === 'settings'" :preferences="preferences" :account="user" @saved="preferences = $event" @account-saved="user = $event" />
        <p v-else-if="!workspaceReady && !dataError" class="empty" role="status">正在读取仓库数据…</p>
        <template v-if="workspaceReady">
          <KeepAlive>
            <Dashboard v-if="page === 'dashboard'" :summary="summary" :restricted="!isAdmin" :today="workspaceInfo.today" :zone="workspaceInfo.zone" :mobile="mobile" :warehouse="warehouse" @navigate="navigate" @low-stock="openLowStock" @action="action" />
          </KeepAlive>
          <KeepAlive :max="1">
            <StockForm v-if="page === 'operations'" :key="operationKey" :app-name="branding.name" :slots="slots" :products="products" :warehouse="warehouse"
              :mobile="mobile" :initial-slot-id="initialSlotId" :initial-mode="preset" :token="token" :stock-needs-refresh="stockNeedsRefresh" :checking-stock="checkingStock || !!dataError"
              @saved="refreshAfterStockSave" @reload="refresh" @locked="stockLocked = $event" />
          </KeepAlive>
          <KeepAlive>
            <CatalogView v-if="isAdmin && page === 'inventory'" page="inventory" :low-stock-request="lowStockRequest"
              :products="products" :shelves="shelves" :slots="slots" :warehouse="warehouse" :user="user" :mobile="mobile"
              @changed="refresh" @locked="stockLocked = $event" @history="openHistory" @stock="openStock" />
          </KeepAlive>
          <CatalogView v-if="isAdmin && ['products', 'shelves'].includes(page)" :page="page" :products="products" :shelves="shelves"
            :slots="slots" :warehouse="warehouse" :user="user" :mobile="mobile" @changed="refresh" @locked="stockLocked = $event" @history="openHistory" @stock="openStock" />
          <KeepAlive>
            <History v-if="page === 'history'" :warehouse="warehouse" :zone="workspaceInfo.zone" :today="workspaceInfo.today" :mobile="mobile" :own-only="!isAdmin" :initial-slot="historySlot" :history-request="historyRequest" :products="historyProducts" :slots="historySlots" :operators="historyOperators" />
          </KeepAlive>
          <Reports v-if="isAdmin && page === 'reports' && summary" :catalog="historyProducts" :slots="slots" :warehouse="warehouse" :today="summary.today" :units="summary.units.map(u => u.unit)" />
        </template>
      </main>
      <nav v-if="mobile" class="mobile-nav" :style="{ '--mobile-nav-count': mobileNavigation.length }" aria-label="手机主导航">
        <a v-for="item in mobileNavigation" :key="item.id" :href="url(item.id)" :class="{ active: page === item.id }" :aria-current="page === item.id ? 'page' : undefined" @click.prevent="navigate(item.id)">
          <component :is="item.id === 'operations' ? ScanLine : item.icon" :size="21" />
          {{ ({ dashboard: '首页', operations: '扫码', inventory: '库存', history: '记录', settings: '设置' } as Record<string, string>)[item.id] }}
        </a>
      </nav>
    </div>
  </div>
</template>
