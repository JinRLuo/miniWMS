const { getBranding, showBranding, logoFailed } = require('../../utils/branding')
const { api } = require('../../utils/api')
const { guard, shareAppEntry } = require('../../utils/page')
Page({
  onShareAppMessage: shareAppEntry,
  logoFailed,
  data: { brand: getBranding(), loading: true, error: '', busy: false, user: null, unit: 'JIN', saved: false, displayName: '', nameBusy: false, nameError: '', nameSaved: false },
  async onShow() {
    showBranding(this)
    const app = await guard(this)
    if (app) this.setData({ loading: false, user: app.user, unit: app.preferences.weightUnit, displayName: app.user.displayName || '', nameSaved: false })
  },
  nameInput(event) { if (!this.data.nameBusy) this.setData({ displayName: event.detail.value, nameSaved: false }) },
  async saveName() {
    if (this.data.nameBusy) return
    const displayName = this.data.displayName.trim()
    if (!displayName || displayName.length > 100) {
      this.setData({ nameError: '请填写员工姓名，最多 100 个字符', nameSaved: false }); return
    }
    this.setData({ nameBusy: true, nameError: '', nameSaved: false })
    try {
      const user = await api('/auth/profile', { displayName }, 'PUT')
      getApp().user = user
      this.setData({ user, displayName: user.displayName, nameSaved: true })
    } catch (error) { this.setData({ nameError: error.message }) }
    finally { this.setData({ nameBusy: false }) }
  },
  unit(event) { if (!this.data.busy) this.setData({ unit: event.currentTarget.dataset.unit, saved: false }) },
  input(event) { if (!this.data.busy) this.setData({ [event.currentTarget.dataset.field]: event.detail.value }) },
  async save() {
    if (this.data.busy) return
    this.setData({ busy: true, error: '', saved: false })
    try {
      const result = await api('/auth/preferences', { weightUnit: this.data.unit }, 'PUT')
      getApp().preferences = result
      this.setData({ saved: true })
    } catch (error) { this.setData({ error: error.message }) }
    finally { this.setData({ busy: false }) }
  },
})
