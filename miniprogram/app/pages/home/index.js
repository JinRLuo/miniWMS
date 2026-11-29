const { api } = require('../../utils/api')
const { guard } = require('../../utils/page')
const { weight, unitLabel, movement } = require('../../utils/model')
Page({
  data: { loading: true, error: '', admin: false, name: '', warehouse: '', today: '', metrics: [], recent: [], lowStock: 0, trend: [] },
  onShow() { this.load() },
  async onPullDownRefresh() { try { await this.load() } finally { wx.stopPullDownRefresh() } },
  async load() {
    const version = this._version = (this._version || 0) + 1
    this.setData({ loading: true, error: '' })
    const app = await guard(this, 'home')
    if (!app) return
    if (app.operation) { wx.switchTab({ url: '/pages/operations/index' }); return }
    const admin = app.user.role === 'ADMIN'
    this.setData({ admin, name: app.user.displayName, warehouse: app.warehouse.name })
    try {
      const [context, history] = await Promise.all([
        api(admin ? '/reports/summary' : '/stock/context'),
        api('/stock/movements?mine=' + !admin),
      ])
      if (this._version !== version) return
      const preference = this.data.fish ? app.preferences.weightUnit : 'JIN'
      const units = admin ? context.units : []
      const trendUnit = this.data.fish ? '斤' : (units[0] || {}).unit
      const trend = admin && trendUnit ? await api('/reports/trend?unit=' + encodeURIComponent(trendUnit)) : []
      if (this._version !== version) return
      const total = units.find(unit => unit.unit === trendUnit) || {}
      const metric = field => this.data.fish ? weight(total[field] || 0, preference) :
        units.map(row => weight(row[field], preference, row.unit) + ' ' + row.unit).join(' / ') || '0'
      const metricUnit = this.data.fish ? unitLabel(preference) : ''
      const max = Math.max(1, ...trend.map(row => Math.max(row.inbound, row.outbound)))
      this.setData({ today: context.today, lowStock: context.lowStock || 0,
        metrics: admin ? [
          { label: '当前总库存', value: metric('quantity'), unit: metricUnit },
          { label: '启用' + this.data.productLabel, value: context.products, unit: '种' },
          { label: '今日入库', value: metric('inbound'), unit: metricUnit },
          { label: '今日出库', value: metric('outbound'), unit: metricUnit },
        ] : [],
        recent: history.rows.slice(0, 5).map(row => movement(row, preference, context.zone)),
        trend: trend.map(row => ({ date: row.date.slice(5), inHeight: Math.max(2, row.inbound / max * 100),
          outHeight: Math.max(2, row.outbound / max * 100),
          label: row.date + '，入库 ' + weight(row.inbound, preference, trendUnit) + (this.data.fish ? unitLabel(preference) : trendUnit) + '，出库 ' + weight(row.outbound, preference, trendUnit) + (this.data.fish ? unitLabel(preference) : trendUnit) })),
        trendUnit: this.data.fish ? unitLabel(preference) : trendUnit || '',
        error: app.entryError || '',
      })
      app.entryError = ''
    } catch (error) { if (version === this._version) this.setData({ error: error.message }) }
    finally { if (version === this._version) this.setData({ loading: false }) }
  },
  action(event) { getApp().openOperation({ mode: event.currentTarget.dataset.mode || 'IN', scan: !!event.currentTarget.dataset.scan }) },
  history() { wx.switchTab({ url: '/pages/history/index' }) },
  settings() { wx.navigateTo({ url: '/pages/settings/index' }) },
  inventory() { wx.switchTab({ url: '/pages/inventory/index' }) },
})
