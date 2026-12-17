const { getBranding, showBranding, logoFailed } = require('../../utils/branding')
const { api } = require('../../utils/api')
const { shareAppEntry } = require('../../utils/page')

Page({
  onShareAppMessage: shareAppEntry,
  logoFailed,
  data: { brand: getBranding(), loading: true, busy: false, error: '', verificationCode: '', account: '', pending: false, done: false, cancelled: false },
  onLoad(query) {
    try { this._ticket = decodeURIComponent(query.scene || query.ticket || '') } catch (_) { this._ticket = '' }
    if (/^[0-9a-f]{32}$/.test(this._ticket)) getApp().webLoginTicket = this._ticket
  },
  onShow() { showBranding(this); return this.load() },
  async load() {
    const app = getApp()
    const ticket = app.webLoginTicket || this._ticket
    if (this.data.busy || (this.data.done && ticket === this._ticket)) return
    this._ticket = ticket
    this.setData({ loading: true, error: '', done: false, pending: false, verificationCode: '' })
    try {
      if (!/^[0-9a-f]{32}$/.test(ticket || '')) throw new Error('登录码无效，请用微信扫一扫网页上的小程序码')
      await app.ready()
      this.setData({ account: app.user.displayName + ' · 账号 #' + app.user.id, pending: app.user.approved === false })
      if (app.user.approved === false) throw new Error('账号尚未授权，请先联系管理员授权后再确认网页登录')
      const result = await api('/auth/wechat/web/scan/' + ticket)
      if (ticket !== this._ticket) return
      this._expiresAt = result.expiresAt
      this.setData({ verificationCode: result.verificationCode, done: result.state === 'CONFIRMED' })
    } catch (error) { if (ticket === this._ticket) this.setData({ error: error.message }) }
    finally { if (ticket === this._ticket) this.setData({ loading: false }) }
  },
  async confirm() {
    if (this.data.loading || this.data.busy || this.data.done || !this.data.verificationCode) return
    if (Date.now() >= this._expiresAt) { this.setData({ error: '登录码已过期，请在网页刷新后重新扫码', verificationCode: '' }); return }
    this.setData({ busy: true, error: '' })
    try {
      await api('/auth/wechat/web/confirm', { ticket: this._ticket })
      getApp().webLoginTicket = ''
      this.setData({ done: true, cancelled: false })
    } catch (error) { this.setData({ error: error.message }) }
    finally { this.setData({ busy: false }) }
  },
  async cancel() {
    if (this.data.busy || this.data.loading || this.data.done || !this.data.verificationCode) return
    this.setData({ busy: true, error: '' })
    try {
      await api('/auth/wechat/web/cancel', { ticket: this._ticket })
      getApp().webLoginTicket = ''
      this.setData({ done: true, cancelled: true })
    } catch (error) { this.setData({ error: error.message }) }
    finally { this.setData({ busy: false }) }
  },
  async refresh() {
    try { await getApp().refreshAccess(); await this.load() }
    catch (error) { this.setData({ error: error.message }) }
  },
  home() { getApp().webLoginTicket = ''; wx.reLaunch({ url: '/pages/home/index' }) },
})
