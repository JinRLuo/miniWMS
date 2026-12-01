const { api, ApiError } = require('../../utils/api')
const { guard, warehouseData } = require('../../utils/page')
const { scanToken, pieceInput, pieceText, quantityInput, weightText, inputWeight, requestId, slotView, decimal } = require('../../utils/model')
const pendingStore = require('../../utils/pending')

Page({
  data: { loading: true, busy: false, locating: false, error: '', mode: 'IN', query: '', quantity: '', pieceCount: '', note: '',
    unit: '斤', inputUnit: 'JIN', metric: false, slots: [], options: [], selected: null, preview: '', previewPieces: '', validation: '', pending: null, result: null },
  onShow() { this.load() },
  async onPullDownRefresh() {
    try { if (!this.data.busy) await this.load() } finally { wx.stopPullDownRefresh() }
  },
  async load() {
    if (this.data.busy || this.data.locating) return
    const version = this._version = (this._version || 0) + 1
    this.setData({ loading: true, error: '' })
    const app = await guard(this, 'operations')
    if (!app || version !== this._version) return
    this._owner = app.user.id
    this._preference = this.data.fish ? app.preferences.weightUnit : 'JIN'
    try {
      const pending = pendingStore.read(this._owner)
      this.setData({ pending, inputUnit: this._preference, metric: this.data.fish && this._preference === 'GRAM', unit: this.data.fish ? this._preference === 'GRAM' ? 'g' : '斤' : '', quantity: '', pieceCount: '', note: '', preview: '', previewPieces: '', validation: '', result: null })
      const slots = await this.loadLocations()
      if (version !== this._version) return
      const entry = app.operation
      app.operation = null
      if (pending) {
        this.setData({ mode: pending.mode, selected: pending.slot, error: '有一笔操作尚未确认结果，请先重试原请求。' })
        this.setUnit(pending.slot)
      } else if (entry) {
        this.setData({ mode: entry.mode === 'OUT' ? 'OUT' : 'IN', selected: null })
        if (entry.token) await this.resolve(entry.token)
        else if (entry.slotId) this.select(slots.find(slot => slot.id === entry.slotId))
        if (entry.scan) await this.scan()
      }
    } catch (error) { if (version === this._version) this.setData({ error: error.message }) }
    finally { if (version === this._version) this.setData({ loading: false }) }
  },
  async loadLocations() {
    const context = await api('/stock/context')
    const slots = context.locations.map(slot => slotView(slot, this._preference))
    const selected = this.data.selected && slots.find(slot => slot.id === this.data.selected.id) || null
    this.setData({ slots, selected, options: slots, query: '' })
    if (selected) this.setUnit(selected)
    return slots
  },
  setUnit(slot) {
    const inputUnit = this._preference === 'GRAM' ? this.data.inputUnit === 'KILOGRAM' ? 'KILOGRAM' : 'GRAM' : 'JIN'
    this.setData({ inputUnit, metric: this.data.fish && this._preference === 'GRAM',
      unit: this.data.fish ? inputUnit === 'KILOGRAM' ? 'kg' : inputUnit === 'GRAM' ? 'g' : '斤' : slot.unit || '件' })
  },
  changeInputUnit(event) {
    if (this.locked() || !this.data.fish || this._preference !== 'GRAM') return
    const next = event.currentTarget.dataset.unit
    if (!['GRAM', 'KILOGRAM'].includes(next) || next === this.data.inputUnit) return
    let quantity = ''
    try {
      if (this.data.quantity !== '') quantity = String(inputWeight(quantityInput(this.data.quantity, this._preference, true, this.data.inputUnit), next))
      this.setData({ inputUnit: next, quantity, unit: next === 'KILOGRAM' ? 'kg' : 'g', result: null })
      this.updatePreview()
    } catch (error) { this.setData({ validation: error.message }) }
  },
  locked() { return this.data.busy || this.data.locating || !!this.data.pending },
  mode(event) {
    if (this.locked()) return
    const mode = event.currentTarget.dataset.mode
    if (mode !== this.data.mode) this.setData({ mode, quantity: '', pieceCount: '', preview: '', previewPieces: '', validation: '', result: null, error: '' })
  },
  input(event) {
    if (this.locked()) return
    const field = event.currentTarget.dataset.field
    this.setData({ [field]: event.detail.value, result: null })
    if (field === 'query') {
      const query = event.detail.value.trim().toLowerCase()
      this.setData({ options: this.data.slots.filter(slot => [slot.code, slot.productName, slot.sku].some(value => String(value || '').toLowerCase().includes(query))) })
    }
    if (field === 'quantity' || field === 'pieceCount') this.updatePreview()
  },
  pick(event) { if (!this.locked()) this.select(this.data.options[Number(event.detail.value)]) },
  select(slot) {
    if (!slot) return
    if (slot.warehouseId !== getApp().warehouse.id) throw new Error('该库位不属于当前仓库，请先切换仓库')
    this.setUnit(slot)
    this.setData({ selected: slotView(slot, this._preference), error: '', result: null, quantity: '', pieceCount: '', preview: '', previewPieces: '', validation: '' })
  },
  async resolve(token) {
    const slot = await api('/slots/resolve/' + scanToken(token))
    const app = getApp()
    if (slot.warehouseId !== app.warehouse.id) {
      app.selectWarehouse(slot.warehouseId)
      this.setData(Object.assign(warehouseData(app), { selected: null, slots: [], options: [], quantity: '', pieceCount: '', preview: '', previewPieces: '', result: null }))
      this._preference = this.data.fish ? app.preferences.weightUnit : 'JIN'
      await this.loadLocations()
    }
    this.select(slot)
  },
  async locate() {
    if (this.locked()) return
    const code = this.data.query.trim()
    if (!code) { this.setData({ error: '请输入完整' + this.data.slotLabel + '编号' }); return }
    this.setData({ locating: true, error: '' })
    try { this.select(await api('/slots/by-code/' + encodeURIComponent(code))) }
    catch (error) { this.setData({ error: error.message }) }
    finally { this.setData({ locating: false }) }
  },
  async scan() {
    if (this.locked()) return
    this.setData({ locating: true, error: '' })
    try {
      const value = await new Promise((resolve, reject) => wx.scanCode({ scanType: ['qrCode'], success: resolve, fail: reject }))
      await this.resolve(value.result || value.path)
    } catch (error) {
      if (!String(error.errMsg || '').includes('cancel')) this.setData({ error: error.message || '扫码失败，请允许相机权限或输入完整库位编号' })
    } finally { this.setData({ locating: false }) }
  },
  validate() {
    const { selected, mode, quantity } = this.data
    if (!selected) throw new Error('请先扫描或选择' + this.data.slotLabel)
    if (selected.warehouseId !== getApp().warehouse.id) throw new Error('所选库位不属于当前仓库，请重新选择')
    if (!selected.active) throw new Error('该库位已停用')
    if (!selected.productId) throw new Error('该库位尚未绑定商品，请在电脑端货架管理中绑定')
    if (mode === 'IN' && !selected.productActive) throw new Error('商品已停用，无法入库')
    const value = quantityInput(quantity, this._preference, this.data.fish, this.data.inputUnit)
    if (mode === 'OUT' && value > selected.quantity) throw new Error('出库数量不能超过当前库存 ' + selected.amount)
    if (mode === 'IN' && selected.quantity + value > 2147483647) throw new Error('入库后库存超出允许范围')
    if (this.data.fish) {
      const pieces = pieceInput(this.data.pieceCount)
      if (selected.pieceCount == null) throw new Error('个数待盘点，请先联系管理员录入实际个数')
      const after = selected.pieceCount + (mode === 'IN' ? pieces : -pieces)
      if (after < 0) throw new Error('出库个数不能超过当前个数库存 ' + selected.pieceCount)
      if (after > 2147483647) throw new Error('入库后个数超出允许范围')
      if ((decimal(selected.quantity + (mode === 'IN' ? value : -value)) === 0) !== (after === 0)) throw new Error('重量和个数须同时清零或同时有结余')
    }
    return value
  },
  updatePreview() {
    if (!this.data.quantity || !this.data.selected) { this.setData({ preview: '', previewPieces: '', validation: '' }); return }
    try {
      const value = this.validate()
      const after = decimal(this.data.selected.quantity + (this.data.mode === 'IN' ? value : -value))
      this.setData({ preview: weightText(after, this._preference, this.data.selected.unit),
        previewPieces: this.data.fish ? pieceText(this.data.selected.pieceCount + (this.data.mode === 'IN' ? 1 : -1) * Number(this.data.pieceCount)) : '', validation: '' })
    } catch (error) { this.setData({ preview: '', previewPieces: '', validation: error.message }) }
  },
  async submit() {
    if (this.locked() || this.data.loading) return
    try {
      const quantity = this.validate()
      const pending = { mode: this.data.mode, slot: this.data.selected, preference: this._preference,
        warehouseId: getApp().warehouse.id, path: '/stock/' + this.data.mode.toLowerCase(),
        body: { requestId: requestId(), slotId: this.data.selected.id, productId: this.data.selected.productId,
          quantity, ...(this.data.fish ? { pieceCount: pieceInput(this.data.pieceCount) } : {}), note: this.data.note.trim() } }
      // Persist before sending, so a closed page/process can safely recover the same request.
      pendingStore.save(this._owner, pending)
      this.setData({ pending, error: '', result: null })
      await this.send()
    } catch (error) { this.setData({ error: error.message }) }
  },
  async send() {
    if (this.data.busy || !this.data.pending) return
    const pending = this.data.pending
    const app = getApp()
    if (!app.user || app.user.id !== this._owner || pending.warehouseId !== app.warehouse.id) {
      this.setData({ error: '请使用原操作账号和仓库确认这笔请求' }); return
    }
    if (app._stockBusy) { this.setData({ error: '正在确认原请求，请稍后重试' }); return }
    this.setData({ busy: true, error: '' })
    app._stockBusy = true
    try {
      const result = await api(pending.path, pending.body)
      pendingStore.clear(this._owner)
      const change = result.changes[0]
      const selected = Object.assign({}, pending.slot, { quantity: change.afterQty, pieceCount: change.afterPieces })
      const preference = this.data.fish ? app.preferences.weightUnit : 'JIN'
      const slots = this.data.slots.map(slot => slot.id === selected.id ? slotView(selected, preference) : slot)
      this.setData({ pending: null, result: { documentNo: result.documentNo,
        amount: weightText(change.afterQty, preference, selected.unit), pieces: pieceText(change.afterPieces) },
        selected: slotView(selected, preference), slots, options: slots, query: '',
        quantity: '', pieceCount: '', note: '', preview: '', previewPieces: '', validation: '' })
    } catch (error) {
      if (error instanceof ApiError && error.status >= 400 && error.status < 500 && ![401, 403, 408, 429].includes(error.status)) {
        pendingStore.clear(this._owner)
        this.setData({ pending: null, error: error.message })
        // Refresh the selected slot after a stock conflict without changing the entered quantity.
        try {
          const slot = await api('/slots/by-code/' + encodeURIComponent(pending.slot.code))
          this.setData({ selected: slotView(slot, this._preference) }); this.updatePreview()
        } catch (_) {}
      } else {
        this.setData({ error: '未确认操作结果。请重试原请求，系统会使用同一请求编号，避免重复记账。' })
      }
    } finally { app._stockBusy = false; this.setData({ busy: false }) }
  },
})
