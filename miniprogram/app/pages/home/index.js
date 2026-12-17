const { refreshBranding, showBranding } = require('../../utils/branding')
const { api, query } = require('../../utils/api')
const { guard, openHistory, shareAppEntry } = require('../../utils/page')
const { movement } = require('../../utils/model')
const { reportRange, stockOverview, warehouseReport } = require('../../utils/reports')

const emptyOverview = {
  overview: null, products: 0, occupiedSlots: 0, slots: 0, lowStock: 0,
  units: [], unitIndex: 0, report: null, reportRange: null, reportError: '', reportLoading: false, selectedBar: -1,
}

const initialData = () => ({
  loading: true, error: '', admin: false, name: '', today: '', recent: [], recentError: '',
  days: 7, ...emptyOverview,
})

Page({
  onShareAppMessage: shareAppEntry,
  data: initialData(),
  resetView() {
    this._reportVersion = (this._reportVersion || 0) + 1
    this.setData(initialData())
  },
  onShow() { showBranding(this, true); this.load() },
  async onPullDownRefresh() {
    refreshBranding()
    showBranding(this, true)
    try { await this.load() } finally { wx.stopPullDownRefresh() }
  },
  async load() {
    const version = this._version = (this._version || 0) + 1
    const app = await guard(this, 'home')
    if (!app || version !== this._version) return
    if (app.operation) { wx.switchTab({ url: '/pages/operations/index' }); return }
    const admin = app.user.role === 'ADMIN'
    this._preference = (app.preferences && app.preferences.weightUnit) || 'JIN'
    this.setData({ admin, name: app.user.displayName || '' })
    try {
      const [context, history] = await Promise.all([
        api(admin ? '/reports/summary' : '/stock/context'),
        api('/stock/movements?mine=' + !admin).catch(error => ({ rows: [], error: error.message })),
      ])
      if (this._version !== version) return
      const recent = history.rows.slice(0, 5).map(row => movement(row, this._preference, context.zone))
      const update = { today: context.today, recent, recentError: history.error || '', error: app.entryError || '', loading: false }
      app.entryError = ''
      if (!admin) { this.setData(update); return }
      const fallback = { unit: (this.data.fish || (app.warehouse && app.warehouse.dashboardUnit === 'WEIGHT')) ? '斤' : '件', quantity: 0, inbound: 0, outbound: 0 }
      const units = context.units.length ? context.units : [fallback]
      const previousUnit = this.data.units[this.data.unitIndex]
      const unitIndex = Math.max(0, units.findIndex(row => previousUnit && row.unit === previousUnit.unit))
      const keepReport = this.data.report && this.data.today === context.today && previousUnit.unit === units[unitIndex].unit &&
        this._reportPreference === this._preference
      this.setData({ ...update, products: context.products, occupiedSlots: context.occupiedSlots, slots: context.slots,
        lowStock: context.lowStock, units, unitIndex, overview: stockOverview(units[unitIndex], this._preference) })
      await this.loadReport(keepReport)
    } catch (error) {
      if (version !== this._version) return
      if (error.status === 401 || error.status === 403) this.resetView()
      this.setData({ error: this.data.today ? '工作台刷新失败，显示上次数据。' + error.message : error.message, loading: false })
    }
  },
  async loadReport(keepReport = false) {
    if (!this.data.admin || !this.data.overview) return
    const version = this._reportVersion = (this._reportVersion || 0) + 1
    const { units, unitIndex, today, days } = this.data
    const unit = units[unitIndex].unit
    if (!keepReport) this.setData({ report: null, reportError: '', reportLoading: true, selectedBar: -1 })
    try {
      const range = reportRange(today, days)
      const [series, products] = unit ? await Promise.all([
        api('/reports/trend' + query({ ...range, unit })),
        api('/reports/products' + query(range)),
      ]) : [[], []]
      if (version !== this._reportVersion) return
      this._reportPreference = this._preference
      const report = warehouseReport(series, products, days, unit, this._preference)
      this.setData({ report, reportRange: range, reportError: '', reportLoading: false,
        selectedBar: this.data.selectedBar < report.bars.length ? this.data.selectedBar : -1 })
    } catch (error) {
      if (version === this._reportVersion) this.setData({ reportError: error.message, reportLoading: false })
    }
  },
  retryReport() { return this.loadReport() },
  changeDays(event) {
    const days = Number(event.currentTarget.dataset.days)
    if (![7, 30].includes(days) || days === this.data.days) return
    this.setData({ days })
    return this.loadReport()
  },
  changeUnit(event) {
    const unitIndex = Number(event.detail.value)
    const total = this.data.units[unitIndex]
    if (!total || unitIndex === this.data.unitIndex) return
    this.setData({ unitIndex, overview: stockOverview(total, this._preference) })
    return this.loadReport()
  },
  selectBar(event) {
    const index = Number(event.currentTarget.dataset.index)
    this.setData({ selectedBar: index === this.data.selectedBar ? -1 : index })
  },
  action(event) { getApp().openOperation({ mode: event.currentTarget.dataset.mode || 'IN', scan: !!event.currentTarget.dataset.scan }) },
  history() { openHistory() },
  settings() { wx.navigateTo({ url: '/pages/settings/index' }) },
  openLowStock() {
    const app = getApp()
    app.lowStockWarehouse = app.warehouse.id
    wx.switchTab({ url: '/pages/inventory/index', fail: () => { app.lowStockWarehouse = null } })
  },
})
