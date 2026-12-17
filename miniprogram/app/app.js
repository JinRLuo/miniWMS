const { api, restoreSession, clearSession, setWarehouse, onExpired, onPending, onWarehouseDenied } = require('./utils/api')
const { refreshBranding } = require('./utils/branding')
const { entryToken } = require('./utils/model')
const { baseUrl } = require('./config')
const pendingStore = require('./utils/pending')
const warehouseKey = userId => 'wms:warehouse:' + baseUrl + ':' + userId

App({
  user: null,
  preferences: { weightUnit: 'JIN' },
  warehouse: null,
  warehouses: [],
  operation: null,
  historySlot: null,
  lowStockWarehouse: null,
  entryError: '',
  webLoginTicket: '',
  onLaunch() {
    onExpired(() => this.expire())
    onPending(() => this.openPending())
    onWarehouseDenied(() => this.openPending(false))
  },
  onShow(options) {
    refreshBranding()
    if (!this._initializing) this._ready = null
    if (options && options.path === 'pages/web-login/index') {
      const query = options.query || {}
      try {
        const ticket = decodeURIComponent(query.scene || query.ticket || '')
        this.webLoginTicket = /^[0-9a-f]{32}$/.test(ticket) ? ticket : ''
      } catch (_) { this.webLoginTicket = '' }
      return
    }
    try {
      const token = entryToken(options)
      if (token) {
        this.operation = { token, mode: 'IN' }
        if (this.user && this.user.approved !== false && this.warehouse) wx.switchTab({ url: '/pages/operations/index' })
      }
    } catch (error) { this.entryError = error.message }
  },
  ready() {
    if (this._initializing) return this._initializing
    if (!this._ready) {
      const request = (async () => {
        let user
        try { user = await restoreSession() }
        catch (error) {
          if (error.status !== 401) throw error
          user = await this.authenticate()
        }
        // A browser password session must never grant access to a different WeChat identity.
        if (!user.wechatBound) user = await this.authenticate()
        this.user = user
        if (user.approved !== false) {
          try { await this.loadSettings() }
          catch (error) { if (error.code !== 'ACCOUNT_PENDING') throw error }
        }
        else { this.warehouse = null; this.warehouses = []; setWarehouse(null) }
        return this.user
      })().catch(error => {
        if (this._ready === request) this._ready = null
        throw error
      }).finally(() => { if (this._initializing === request) this._initializing = null })
      this._ready = this._initializing = request
    }
    return this._ready
  },
  async loadSettings() {
    const [warehouses, preferences] = await Promise.all([api('/warehouses'), api('/auth/preferences')])
    const pending = pendingStore.read(this.user.id)
    const selected = pending ? pending.warehouseId : this.warehouse && this.warehouse.id || wx.getStorageSync(warehouseKey(this.user.id))
    const warehouse = warehouses.find(item => item.id === selected) || warehouses.find(item => item.type === 'FISH_MAW') || warehouses[0]
    this.warehouses = warehouses
    this.warehouse = warehouse || null
    this.preferences = preferences
    setWarehouse(warehouse ? warehouse.id : null)
  },
  selectWarehouse(id) {
    const warehouse = this.warehouses.find(item => item.id === Number(id))
    if (!warehouse) throw new Error('该仓库不可用，请刷新后重试')
    if (this._stockBusy) throw new Error('正在提交出入库，请完成后再切换仓库')
    const pending = pendingStore.read(this.user.id)
    if (pending && pending.warehouseId !== warehouse.id) {
      const original = this.warehouses.find(item => item.id === pending.warehouseId)
      throw new Error('请先在' + (original ? original.name : '原仓库') + '确认待处理的出入库，再切换仓库')
    }
    wx.setStorageSync(warehouseKey(this.user.id), warehouse.id)
    this.warehouse = warehouse
    setWarehouse(warehouse.id)
  },
  switchWarehouse(id) {
    if (this.warehouse && this.warehouse.id === Number(id)) return
    this.selectWarehouse(id)
    this.operation = null
    this.historySlot = null
    this.lowStockWarehouse = null
    // Recreate cached tab pages so forms and in-flight responses cannot cross warehouses.
    wx.reLaunch({ url: '/pages/home/index' })
  },
  async authenticate() {
    clearSession()
    this.user = null; this.warehouse = null; this.warehouses = []; this.preferences = { weightUnit: 'JIN' }
    const loginCode = await new Promise((resolve, reject) => wx.login({
      success(result) { result.code ? resolve(result.code) : reject(new Error('未获得微信登录凭证，请重试')) },
      fail() { reject(new Error('微信登录失败，请稍后重试')) },
    }))
    this.user = await api('/auth/wechat/login', { loginCode })
    return this.user
  },
  destination() {
    return this.user && this.user.approved === false ? '/pages/pending/index' :
      this.webLoginTicket ? '/pages/web-login/index' :
      !this.warehouse ? '/pages/pending/index' :
      this.operation ? '/pages/operations/index' : '/pages/home/index'
  },
  async refreshAccess() {
    if (!this._initializing) this._ready = null
    return this.ready()
  },
  openPending(accountPending = true) {
    if (this.user && accountPending) this.user.approved = false
    this.warehouse = null; this.warehouses = []; this._ready = null
    setWarehouse(null)
    const pages = getCurrentPages()
    if (!pages.length || pages[pages.length - 1].route !== 'pages/pending/index') {
      wx.reLaunch({ url: '/pages/pending/index' })
    }
  },
  expire() {
    this.user = null; this.warehouse = null; this.warehouses = []; this.preferences = { weightUnit: 'JIN' }; this._ready = null
    setWarehouse(null)
    const pages = getCurrentPages()
    if (!pages.length || pages[pages.length - 1].route !== 'pages/login/index') {
      wx.reLaunch({ url: '/pages/login/index' })
    }
  },
  openOperation(options) {
    this.operation = options
    wx.switchTab({ url: '/pages/operations/index' })
  },
})
