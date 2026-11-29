<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, provide, ref } from 'vue'
import { Archive, ArrowDownUp, BarChart3, Boxes, ChevronRight, ClipboardList, LayoutDashboard, LogOut, Package, ScanLine, Settings as SettingsIcon, Warehouse, Users as UserIcon } from 'lucide-vue-next'
import { api, ApiError, errorMessage, setWarehouse } from './api'
import type { Account, Product, ProductChoice, Shelf, Slot, SlotChoice, OperatorChoice, StockWorkspace, Summary, Warehouse as WarehouseInfo } from './model'
import Dashboard from './components/Dashboard.vue'
import StockForm from './components/StockForm.vue'
import CatalogView from './components/CatalogView.vue'
import History from './components/History.vue'
import Reports from './components/Reports.vue'
import Users from './components/Users.vue'
import Settings from './components/Settings.vue'
import WeChatLogin from './components/WeChatLogin.vue'
import { weightUnitKey, type Preferences } from './weight'
import { showTransfers } from './features'

const warehouses = ref<WarehouseInfo[]>([])
const warehouseId = ref(2)
const warehouse = computed(() => warehouses.value.find(w => w.id === warehouseId.value) ?? { id: 2, name: '鱼胶仓库', type: 'FISH_MAW' as const })
const fish = computed(() => warehouse.value.type === 'FISH_MAW')

const navItems = [
  { id: 'dashboard', name: '工作台', icon: LayoutDashboard },
  { id: 'products', name: '商品管理', icon: Boxes },
  { id: 'shelves', name: '货架管理', icon: Warehouse },
  { id: 'inventory', name: '库存查询', icon: Archive },
  { id: 'operations', name: '库存操作', icon: ArrowDownUp },
  { id: 'history', name: '出入库记录', icon: ClipboardList },
  { id: 'reports', name: '统计报表', icon: BarChart3 },
  { id: 'users', name: '账号管理', icon: UserIcon },
  { id: 'settings', name: '个人设置', icon: SettingsIcon },
]
const mobileItems = [navItems[0], navItems[4], navItems[3], navItems[5], navItems[8]]
const mobile = ref(false)
const page = ref('dashboard')
const token = ref<string | null>(null)
const preset = ref<'IN' | 'OUT' | 'TRANSFER'>('IN')
const operationKey = ref(0)
const initialSlotId = ref<number | null>(null)
const historySlot = ref('')
const user = ref<Account>()
const preferences = ref<Preferences>({ weightUnit: 'JIN' })
provide(weightUnitKey, computed(() => fish.value ? preferences.value.weightUnit : 'JIN'))
const summary = ref<Summary>()
const workspaceReady = ref(false)
const workspaceInfo = ref({ zone: 'Asia/Shanghai', today: '' })
const historyProducts = ref<ProductChoice[]>([])
const historySlots = ref<SlotChoice[]>([])
const historyOperators = ref<OperatorChoice[]>([])
const products = ref<Product[]>([])
const shelves = ref<Shelf[]>([])
const slots = ref<Slot[]>([])
const username = ref('')
const password = ref('')
const opening = ref(true)
const busy = ref(false)
const error = ref('')
const loginNotice = ref('')
const loginMode = ref<'wechat' | 'password'>('wechat')
const dataError = ref('')
const stockLocked = ref(false)
let loadVersion = 0

const title = computed(() => fish.value && page.value === 'products' ? '鱼胶规格' : navItems.find(item => item.id === page.value)?.name ?? '工作台')
const isAdmin = computed(() => user.value?.role === 'ADMIN')
const operatorPages = new Set(['dashboard', 'operations', 'history', 'settings'])
const navigation = computed(() => navItems.filter(item => isAdmin.value || operatorPages.has(item.id)))
const mobileNavigation = computed(() => mobileItems.filter(item => isAdmin.value || operatorPages.has(item.id)))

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
function navigate(next: string) {
  if (!(mobile.value ? mobileNavigation.value : navigation.value).some(item => item.id === next)) return
  if (page.value === next && !token.value) return
  if (next !== 'history') historySlot.value = ''
  if (next === 'operations') { preset.value = 'IN'; initialSlotId.value = null }
  history.pushState({}, '', url(next))
  readLocation()
  window.scrollTo(0, 0)
}
async function switchWarehouse(id: number) {
  if (id === warehouseId.value || !warehouses.value.some(w => w.id === id)) return
  if (stockLocked.value) { dataError.value = '请先确认当前出入库结果，再切换仓库。'; return }
  warehouseId.value = id
  localStorage.setItem('wms:warehouse', String(id))
  setWarehouse(id)
  token.value = null
  initialSlotId.value = null
  historySlot.value = ''
  history.pushState({}, '', url('dashboard'))
  page.value = 'dashboard'
  summary.value = undefined
  workspaceReady.value = false
  products.value = []; shelves.value = []; slots.value = []
  await refresh()
}
async function prepareWarehouse() {
  if (!user.value || user.value.approved === false) return
  const [available, settings] = await Promise.all([api<WarehouseInfo[]>('/warehouses'), api<Preferences>('/auth/preferences')])
  warehouses.value = available
  if (!available.length) throw new Error('当前没有可用仓库，请联系管理员')
  if (!available.some(w => w.id === warehouseId.value)) {
    warehouseId.value = (available.find(w => w.type === 'FISH_MAW') ?? available[0]).id
    setWarehouse(warehouseId.value)
    localStorage.setItem('wms:warehouse', String(warehouseId.value))
    history.replaceState({}, '', url(page.value))
  }
  preferences.value = settings
  let qrError = ''
  if (token.value) {
    const slot = await api<Slot>('/slots/resolve/' + token.value)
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
  await refresh()
  if (qrError) dataError.value = qrError
}
async function locationChanged() {
  readLocation()
  summary.value = undefined
  workspaceReady.value = false
  try { await prepareWarehouse() } catch (e) { dataError.value = errorMessage(e) }
}
async function retryData() {
  try { await prepareWarehouse() }
  catch (e) { dataError.value = errorMessage(e) }
}
function action(mode: typeof preset.value) {
  if (mode === 'TRANSFER' && !showTransfers) return
  initialSlotId.value = null
  navigate('operations')
  preset.value = mode
  operationKey.value++
}
function openStock(slotId: number, mode: 'IN' | 'OUT') {
  action(mode)
  initialSlotId.value = slotId
}
function openHistory(slot: string) {
  historySlot.value = slot
  navigate('history')
}
function expired() {
  if (!user.value) return
  loadVersion++
  user.value = undefined
  preferences.value = { weightUnit: 'JIN' }
  summary.value = undefined
  workspaceReady.value = false
  historyProducts.value = []; historySlots.value = []; historyOperators.value = []
  products.value = []
  shelves.value = []
  slots.value = []
  error.value = '登录已过期，请重新登录。'
}
function accountPending() {
  loadVersion++
  if (user.value) user.value.approved = false
  workspaceReady.value = false
  summary.value = undefined
  products.value = []; shelves.value = []; slots.value = []
  historyProducts.value = []; historySlots.value = []; historyOperators.value = []
}
async function wechatSignedIn(account: Account) {
  user.value = account
  error.value = ''; loginNotice.value = ''; dataError.value = ''
  readLocation()
  try { await prepareWarehouse() } catch (e) { dataError.value = errorMessage(e) }
}
async function refreshApproval() {
  busy.value = true; dataError.value = ''
  try { await refreshUser(); if (user.value?.approved) { readLocation(); await prepareWarehouse() } }
  catch (e) { dataError.value = errorMessage(e) }
  finally { busy.value = false }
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
      workspaceInfo.value = { zone: nextSummary.zone, today: nextSummary.today }
      products.value = nextProducts; shelves.value = nextShelves; slots.value = nextSlots
      historyProducts.value = nextProducts; historySlots.value = nextSlots
      historyOperators.value = context.historyOperators || []
    } else {
      const context = await api<StockWorkspace>('/stock/context')
      if (loadVersion !== version) return
      summary.value = undefined
      workspaceInfo.value = { zone: context.zone, today: context.today }
      products.value = []; shelves.value = []; slots.value = context.locations
      historyProducts.value = context.historyProducts; historySlots.value = context.historySlots
      historyOperators.value = context.historyOperators || []
    }
    workspaceReady.value = true
    dataError.value = ''
  } catch (e) { if (loadVersion === version) dataError.value = errorMessage(e) }
}
async function login() {
  if (busy.value) return
  busy.value = true
  error.value = ''
  loginNotice.value = ''
  try {
    await api('/auth/login', new URLSearchParams({ username: username.value.trim(), password: password.value }))
    user.value = await api<Account>('/auth/me')
    password.value = ''
    readLocation()
    await prepareWarehouse()
  } catch (e) {
    if (user.value) dataError.value = errorMessage(e)
    else error.value = errorMessage(e)
  }
  finally { busy.value = false }
}
async function logout() {
  try { await api('/auth/logout', undefined, 'POST'); expired(); error.value = '' }
  catch (e) { dataError.value = errorMessage(e) }
}
function passwordChanged() {
  username.value = user.value?.username ?? username.value
  expired()
  password.value = ''
  error.value = ''
  loginNotice.value = '密码修改成功，请使用新密码登录。'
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
})
</script>

<template>
  <div v-if="opening" class="splash"><span class="brand-icon"><Package :size="24" /></span><p role="status">正在打开工作台…</p></div>
  <main v-else-if="!user" class="login-page">
    <section class="login-brand">
      <div class="brand"><span class="brand-icon"><Package :size="25" /></span><strong>Mini WMS</strong></div>
      <div><h1>多仓库存<br>工作台</h1><p>零食、鱼胶，各仓库存清晰有数</p></div>
      <div class="hero-graphic" aria-hidden="true"><i></i><i></i><i></i><i></i><i></i><i></i></div>
    </section>
    <section class="login-form">
      <div class="login-options form-stack">
        <h2>登录仓库</h2>
        <WeChatLogin v-if="loginMode === 'wechat'" @signed-in="wechatSignedIn" />
        <form v-else class="form-stack" @submit.prevent="login">
        <label class="field">账号<input v-model="username" autocomplete="username" required placeholder="输入账号"></label>
        <label class="field">密码<input v-model="password" autocomplete="current-password" type="password" required placeholder="输入密码"></label>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <p v-if="loginNotice" class="success" role="status">{{ loginNotice }}</p>
        <button class="primary" :disabled="busy">{{ busy ? '登录中…' : '登录' }} <ChevronRight :size="17" /></button>
        </form>
        <button class="text-button" type="button" :disabled="busy" @click="loginMode = loginMode === 'wechat' ? 'password' : 'wechat'; error = ''">{{ loginMode === 'wechat' ? '使用账号密码登录' : '使用微信扫码登录' }}</button>
      </div>
    </section>
  </main>
  <main v-else-if="user.approved === false" class="splash">
    <span class="brand-icon"><Package :size="24" /></span>
    <h1>账号等待授权</h1><p>请将账号编号 #{{ user.id }} 告知管理员，授权后刷新即可进入仓库。</p>
    <p v-if="dataError" class="error" role="alert">{{ dataError }}</p>
    <button class="primary" :disabled="busy" @click="refreshApproval">{{ busy ? '刷新中…' : '刷新授权状态' }}</button>
    <button class="text-button" @click="logout">退出当前账号</button>
  </main>
  <div v-else :class="['app-shell', { 'mobile-shell': mobile }]">
    <aside v-if="!mobile" class="sidebar">
      <a class="brand" href="/admin" @click.prevent="navigate('dashboard')"><span class="brand-icon"><Package :size="23" /></span>
        <span><strong>Mini WMS</strong><small>多仓库存管理</small></span></a>
      <div v-if="warehouses.length > 1" class="warehouse-switch" aria-label="切换仓库">
        <button v-for="w in warehouses" :key="w.id" :disabled="stockLocked" :class="{ selected: warehouseId === w.id }" @click="switchWarehouse(w.id)">
          <Warehouse :size="18" /><span>{{ w.name }}<small>{{ w.type === 'FISH_MAW' ? '按格子 · ' + (preferences.weightUnit === 'GRAM' ? '克' : '斤') : '按货架层' }}</small></span>
        </button>
      </div>
      <nav class="side-nav" aria-label="主导航">
        <a v-for="item in navigation" :key="item.id" :href="url(item.id)" :class="{ active: page === item.id }"
          :aria-current="page === item.id ? 'page' : undefined" @click.prevent="navigate(item.id)"><component :is="item.icon" :size="19" />{{ fish && item.id === 'products' ? '鱼胶规格' : item.name }}</a>
      </nav>
    </aside>
    <div class="workspace">
      <header class="topbar">
        <template v-if="mobile"><a class="brand mobile-brand" href="/m" @click.prevent="navigate('dashboard')"><span class="brand-icon"><Package :size="19" /></span>{{ warehouse.name }}</a></template>
        <div v-else class="breadcrumb"><span>{{ warehouse.name }}</span><ChevronRight :size="15" /><strong>{{ title }}</strong></div>
        <div class="profile"><span class="avatar">{{ user.displayName.slice(0, 1) }}</span>
          <span class="profile-name"><strong>{{ user.displayName }}</strong><small>{{ user.role === 'ADMIN' ? '管理员' : '仓库操作员' }}</small></span>
          <button class="icon-button" title="个人设置" aria-label="个人设置" @click="navigate('settings')"><SettingsIcon :size="19" /></button>
          <button class="icon-button" title="退出登录" aria-label="退出登录" @click="logout"><LogOut :size="19" /></button>
        </div>
      </header>
      <main class="page" :key="warehouseId">
        <div v-if="mobile && warehouses.length > 1" class="mobile-warehouse-switch">
          <button v-for="w in warehouses" :key="w.id" :disabled="stockLocked" :class="{ selected: warehouseId === w.id }" @click="switchWarehouse(w.id)">{{ w.name }}</button>
        </div>
        <h1>{{ title }}</h1>
        <p v-if="dataError" class="error" role="alert">{{ dataError }} <button class="text-button" @click="retryData">重试</button></p>
        <p v-if="!workspaceReady && !dataError" class="empty" role="status">正在读取仓库数据…</p>
        <template v-if="workspaceReady">
          <Dashboard v-if="page === 'dashboard'" :summary="summary" :restricted="!isAdmin" :today="workspaceInfo.today" :zone="workspaceInfo.zone" :mobile="mobile" :warehouse="warehouse" @navigate="navigate" @action="action" />
          <StockForm v-else-if="page === 'operations'" :key="operationKey" :slots="slots" :products="products" :warehouse="warehouse" :mobile="mobile" :initial-slot-id="initialSlotId" :initial-mode="preset" :token="token" @changed="refresh" @locked="stockLocked = $event" />
          <CatalogView v-else-if="isAdmin && ['products', 'shelves', 'inventory'].includes(page)" :page="page" :products="products" :shelves="shelves"
            :slots="slots" :warehouse="warehouse" :user="user" :mobile="mobile" @changed="refresh" @history="openHistory" @stock="openStock" />
          <History v-else-if="page === 'history'" :warehouse="warehouse" :zone="workspaceInfo.zone" :today="workspaceInfo.today" :mobile="mobile" :own-only="!isAdmin" :initial-slot="historySlot" :products="historyProducts" :slots="historySlots" :operators="historyOperators" />
          <Reports v-else-if="isAdmin && page === 'reports' && summary" :catalog="products" :slots="slots" :warehouse="warehouse" :today="summary.today" :units="summary.units.map(u => u.unit)" />
          <Users v-else-if="page === 'users' && user.role === 'ADMIN'" @changed="refreshUser" />
          <Settings v-else-if="page === 'settings'" :preferences="preferences" :account="user" @saved="preferences = $event" @password-changed="passwordChanged" />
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
