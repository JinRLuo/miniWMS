const { api, query } = require('../../utils/api')
const { guard, shareAppEntry } = require('../../utils/page')
const { movement, historyRange } = require('../../utils/model')
const empty = today => Object.assign({ from: '', to: '', variety: '', headCount: '', productId: '', slotId: '', type: '', operatorId: '', document: '' }, today ? historyRange(today) : {})
const initialData = () => ({ loading: true, error: '', admin: false, rows: [], form: empty(), varieties: ['全部品种'], heads: ['全部头数'],
  slots: [{ id: '', code: '全部库位' }], products: [{ id: '', label: '全部商品' }], productIndex: 0, operators: [{ id: '', label: '全部操作人' }],
  types: [{ value: '', label: '全部操作' }, { value: 'IN', label: '入库' }, { value: 'OUT', label: '出库' }],
  typeIndex: 0, varietyIndex: 0, headIndex: 0, slotIndex: 0, operatorIndex: 0, appliedRange: '', appliedSlotCode: '', page: 1, more: false, expanded: false })

Page({
  onShareAppMessage: shareAppEntry,
  data: initialData(),
  resetView() {
    this._applied = this._defaultRange = this._today = this._products = null
    this.setData(initialData())
  },
  onShow() { this.initialize() },
  async onPullDownRefresh() { try { await this.initialize() } finally { wx.stopPullDownRefresh() } },
  async initialize() {
    const version = this._version = (this._version || 0) + 1
    const app = await guard(this, 'history')
    if (!app || version !== this._version) return
    const admin = app.user.role === 'ADMIN'
    const changingSlot = app.historySlot != null && this._applied && app.historySlot !== this._applied.slotId
    this.setData({ admin, ...(changingSlot ? { loading: true, error: '' } : {}) })
    try {
      const context = await api('/stock/context')
      if (version !== this._version) return
      this._products = context.historyProducts
      this._zone = context.zone
      const varieties = ['全部品种'].concat([...new Set(this._products.map(product => product.variety).filter(Boolean))].sort())
      const slots = [{ id: '', code: '全部' + this.data.slotLabel }].concat(context.historySlots)
      const products = [{ id: '', label: '全部商品' }].concat(this._products.map(product => ({ id: product.id,
        label: product.sku + ' · ' + product.name + (product.deleted ? '（已删除）' : product.active ? '' : '（已停用）') })))
      const operators = [{ id: '', label: '全部操作人' }].concat(admin ? (context.historyOperators || []).map(user => ({
        id: user.id, label: user.displayName + '（#' + user.id + (user.deleted ? '，已删除' : user.active ? '' : '，已停用') + '）',
      })) : [])
      const initial = app.historySlot
      app.historySlot = null
      const form = { ...this.data.form }
      if (this.data.fish) form.productId = ''
      else { form.variety = ''; form.headCount = '' }
      this._today = context.today
      const defaults = historyRange(context.today)
      if ((!form.from && !form.to) || (this._defaultRange && form.from === this._defaultRange.from && form.to === this._defaultRange.to)) {
        Object.assign(form, defaults)
      }
      this._defaultRange = defaults
      delete form.operator
      if (!admin || !operators.some(user => user.id === form.operatorId)) form.operatorId = ''
      // A normal entry selects all slots. Refreshing the open page keeps its current selection.
      if (initial != null) form.slotId = initial
      // Keep a selected inventory cell visible even if it has no visible history yet.
      if (form.slotId && !slots.some(slot => slot.id === form.slotId)) {
        slots.push({ id: form.slotId, code: admin ? '所选库位（暂无记录）' : '所选库位（暂无本人记录）' })
      }
      const heads = ['全部头数'].concat([...new Set(this._products.filter(product => product.variety === form.variety)
        .map(product => product.headCount).filter(value => value !== null))].sort((a, b) => a - b))
      this.setData({ varieties, slots, operators, products, form, heads,
        productIndex: Math.max(0, products.findIndex(product => product.id === form.productId)),
        varietyIndex: Math.max(0, varieties.indexOf(form.variety)), headIndex: Math.max(0, heads.indexOf(form.headCount)),
        slotIndex: Math.max(0, slots.findIndex(slot => slot.id === form.slotId)),
        operatorIndex: Math.max(0, operators.findIndex(user => user.id === form.operatorId)) })
      this._preference = (app.preferences && app.preferences.weightUnit) || 'JIN'
      await this.apply(false, true)
    } catch (error) {
      if (version !== this._version) return
      if (error.status === 401 || error.status === 403) this.resetView()
      this.setData({ error: this._applied ? '记录刷新失败，显示上次数据。' + error.message : error.message, loading: false })
    }
  },
  toggle() { this.setData({ expanded: !this.data.expanded }) },
  input(event) { this.setData({ ['form.' + event.currentTarget.dataset.field]: event.detail.value }) },
  variety(event) {
    const index = Number(event.detail.value)
    const variety = index ? this.data.varieties[index] : ''
    const heads = ['全部头数'].concat([...new Set((this._products || []).filter(product => product.variety === variety)
      .map(product => product.headCount).filter(value => value !== null))].sort((a, b) => a - b))
    this.setData({ 'form.variety': variety, 'form.headCount': '', varietyIndex: index, heads, headIndex: 0 })
  },
  head(event) { const index = Number(event.detail.value); this.setData({ 'form.headCount': index ? this.data.heads[index] : '', headIndex: index }) },
  product(event) { const index = Number(event.detail.value); this.setData({ 'form.productId': this.data.products[index].id, productIndex: index }) },
  slot(event) { const index = Number(event.detail.value); this.setData({ 'form.slotId': this.data.slots[index].id, slotIndex: index }) },
  type(event) { const index = Number(event.detail.value); this.setData({ 'form.type': this.data.types[index].value, typeIndex: index }) },
  operator(event) {
    const index = Number(event.detail.value)
    const selected = Number.isInteger(index) && this.data.operators[index]
    if (selected) this.setData({ 'form.operatorId': selected.id, operatorIndex: index })
  },
  async reset() {
    this.setData({ form: empty(this._today), varietyIndex: 0, headIndex: 0, productIndex: 0, slotIndex: 0, typeIndex: 0, operatorIndex: 0, heads: ['全部头数'] })
    await this.apply()
  },
  search() { if (!this.data.loading) return this.apply(true) },
  async apply(revealResults = false, refresh = false) {
    if (!this.data.form.from && !this.data.form.to && this._today) this.setData({ form: Object.assign({}, this.data.form, historyRange(this._today)) })
    if (this.data.form.from && this.data.form.to && this.data.form.from > this.data.form.to) {
      this.setData({ error: '开始日期不能晚于结束日期', loading: false }); return
    }
    const sameQuery = refresh && !this.data.loading && this._applied &&
      Object.keys(this.data.form).every(key => this.data.form[key] === this._applied[key])
    this._applied = Object.assign({}, this.data.form)
    const slot = this.data.slots.find(item => item.id === this._applied.slotId)
    const { from, to } = this._applied
    this.setData({ appliedRange: from || to ? (from || '不限') + ' 至 ' + (to || '不限') : '',
      appliedSlotCode: slot && slot.id ? slot.code : '' })
    await this.load(sameQuery ? this.data.page : 1, revealResults, sameQuery)
  },
  async load(page, revealResults = false, keepRows = false) {
    const version = this._version = (this._version || 0) + 1
    if (!keepRows) this.setData({ loading: true, error: '' })
    try {
      const result = await api('/stock/movements' + query(Object.assign({}, this._applied, { mine: !this.data.admin, page })))
      if (version !== this._version) return
      const rows = result.rows.map(row => movement(row, this._preference, this._zone))
      this.setData({ rows, more: result.more, page, error: '', loading: false, ...(revealResults ? { expanded: false } : {}) }, () => {
        if (revealResults && version === this._version) wx.pageScrollTo({ scrollTop: 0, duration: 0 })
      })
    } catch (error) {
      if (version !== this._version) return
      if (error.status === 401 || error.status === 403) {
        this.resetView()
        this.setData({ error: error.message, loading: false })
      } else if (keepRows) {
        this.setData({ error: '记录刷新失败，显示上次数据。' + error.message, loading: false })
      } else this.setData({ error: error.message, rows: [], more: false, loading: false })
    }
  },
  previous() { if (!this.data.loading && this.data.page > 1) return this.load(this.data.page - 1, true) },
  next() { if (!this.data.loading && this.data.more) return this.load(this.data.page + 1, true) },
})
