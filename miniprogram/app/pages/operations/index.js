const { api, ApiError } = require('../../utils/api')
const { guard, warehouseData, syncAccess, shareAppEntry } = require('../../utils/page')
const { isWeightItem, scanTarget, pieceInput, pieceText, quantityInput, weightText, inputWeight, requestId, slotView, decimal } = require('../../utils/model')
const pendingStore = require('../../utils/pending')

function quickChoices(options, mode) {
  return options.filter(slot => slot.active && slot.productId &&
    (mode === 'OUT' ? slot.quantity > 0 : slot.productActive)).slice(0, 6)
}

function matchingSlots(slots, value) {
  const query = value.trim().toLowerCase()
  return query ? slots.filter(slot => [slot.code, slot.productName, slot.sku]
    .some(text => String(text || '').toLowerCase().includes(query))) : slots
}

const blankForm = { quantity: '', pieceCount: '', note: '', noteExpanded: false, preview: '', previewPieces: '', validation: '', result: null }

const initialData = () => ({ ...blankForm, loading: true, busy: false, locating: false, error: '', mode: 'IN', query: '',
  unit: '斤', inputUnit: 'JIN', metric: false, isWeight: false, slots: [], options: [], quick: [], selected: null, pending: null })

Page({
  onShareAppMessage: shareAppEntry,
  data: initialData(),
  resetView() { this.setData(initialData()) },
  onShow() { this.load() },
  async onPullDownRefresh() {
    try { if (!this.data.busy) await this.load() } finally { wx.stopPullDownRefresh() }
  },
  async load() {
    if (this.data.busy || this.data.locating) return
    const version = this._version = (this._version || 0) + 1
    this._checking = true
    try {
      const app = await guard(this, 'operations')
      if (!app || version !== this._version) return
      this._owner = app.user.id
      const preference = (app.preferences && app.preferences.weightUnit) || 'JIN'
      const pending = pendingStore.read(this._owner)
      const entry = pending ? null : app.operation
      const locating = !!(entry && (entry.token || entry.slotId || entry.scan))
      const update = { error: '', result: null, pending }
      if (entry || pending || preference !== this._preference) {
        Object.assign(update, blankForm, { inputUnit: preference, query: '' })
      }
      if (entry) {
        const mode = entry.mode === 'OUT' ? 'OUT' : 'IN'
        Object.assign(update, { mode, selected: null, options: this.data.slots,
          quick: quickChoices(this.data.slots, mode), loading: this.data.loading || locating })
      }
      this._preference = preference
      this.setData(update)
      // A mode shortcut is complete now. Keep a new selection made while the list refreshes.
      if (!locating) app.operation = null
      const slots = await this.loadLocations(version)
      if (version !== this._version) return
      if (pending) {
        this.setData({ mode: pending.mode, selected: pending.slot, error: '有一笔操作尚未确认结果，请先重试原请求。' })
        this.setUnit(pending.slot)
      } else if (locating && app.operation === entry) {
        app.operation = null
        if (entry.token) await this.resolve(entry.token)
        else if (entry.slotId) this.select(slots.find(slot => slot.id === entry.slotId))
        if (entry.scan) await this.scan()
      }
    } catch (error) {
      if (version !== this._version) return
      this.setData({ error: error.message })
    } finally {
      if (version === this._version) {
        this._checking = false
        this.setData({ loading: false })
      }
    }
  },
  async loadLocations(version = this._version) {
    let context
    try { context = await api('/stock/context') }
    catch (error) {
      if (version === this._version) this.setData({ ...blankForm, slots: [], options: [], quick: [], selected: null })
      throw error
    }
    if (version !== this._version) return []
    const slots = context.locations.map(slot => slotView(slot, this._preference))
    const previous = this.data.selected
    const selected = previous && slots.find(slot => slot.id === previous.id && slot.productId === previous.productId && slot.unit === previous.unit) || null
    const options = matchingSlots(slots, this.data.query)
    this.setData({ slots, selected, options, quick: quickChoices(options, this.data.mode), ...(previous && !selected ? blankForm : {}) })
    if (selected) {
      this.setUnit(selected)
      this.updatePreview()
    }
    return slots
  },
  setUnit(slot) {
    const isWeight = this.data.fish || isWeightItem(slot)
    const inputUnit = this._preference === 'GRAM' ? this.data.inputUnit === 'KILOGRAM' ? 'KILOGRAM' : 'GRAM' : 'JIN'
    this.setData({ isWeight, inputUnit, metric: isWeight && this._preference === 'GRAM',
      unit: isWeight ? inputUnit === 'KILOGRAM' ? 'kg' : inputUnit === 'GRAM' ? 'g' : '斤' : slot.unit || '件' })
  },
  changeInputUnit(event) {
    if (this.locked() || !this.data.isWeight || this._preference !== 'GRAM') return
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
  toggleNote() { if (!this.locked()) this.setData({ noteExpanded: !this.data.noteExpanded }) },
  mode(event) {
    if (this.locked()) return
    const mode = event.currentTarget.dataset.mode
    if (mode !== this.data.mode) this.setData({ mode, quick: quickChoices(this.data.options, mode), quantity: '', pieceCount: '', preview: '', previewPieces: '', validation: '', result: null, error: '' })
  },
  input(event) {
    if (this.locked()) return
    const field = event.currentTarget.dataset.field
    this.setData({ [field]: event.detail.value, result: null })
    if (field === 'query') {
      const options = matchingSlots(this.data.slots, event.detail.value)
      this.setData({ options, quick: quickChoices(options, this.data.mode) })
    }
    if (field === 'quantity' || field === 'pieceCount') this.updatePreview()
  },
  pick(event) { if (!this.locked()) this.select(this.data.options[Number(event.detail.value)]) },
  pickQuick(event) {
    if (this.locked() || this.data.selected) return
    const slot = this.data.quick.find(row => row.id === Number(event.currentTarget.dataset.id))
    if (!slot) return
    this.select(slot)
    wx.pageScrollTo({ scrollTop: 0, duration: 0 })
  },
  select(slot) {
    if (!slot) return
    if (slot.warehouseId !== getApp().warehouse.id) throw new Error('该库位不属于当前仓库，请先切换仓库')
    this.setUnit(slot)
    this.setData({ selected: slotView(slot, this._preference), error: '', result: null, quantity: '', pieceCount: '', preview: '', previewPieces: '', validation: '' })
  },
  async resolve(result, path) {
    const { token, code } = scanTarget(result, path)
    const slot = token ? await api('/slots/resolve/' + token) : await api('/slots/resolve/wechat', { code })
    const app = getApp()
    if (slot.warehouseId !== app.warehouse.id) {
      const { mode, loading, locating } = this.data
      app.selectWarehouse(slot.warehouseId)
      syncAccess(this, app)
      this.setData({ ...warehouseData(app), mode, loading, locating })
      this._preference = (app.preferences && app.preferences.weightUnit) || 'JIN'
      await this.loadLocations()
    }
    this.select(slot)
  },
  async locate() {
    if (this.locked()) return
    const code = this.data.query.trim()
    if (!code) { this.setData({ error: '请输入完整' + this.data.slotLabel + '编号' }); return }
    this.cancelBackgroundLoad()
    this.setData({ locating: true, error: '' })
    try { this.select(await api('/slots/by-code/' + encodeURIComponent(code))) }
    catch (error) { this.setData({ error: error.message }) }
    finally { this.setData({ locating: false }) }
  },
  async scan() {
    if (this.locked()) return
    this.cancelBackgroundLoad()
    this.setData({ locating: true, error: '' })
    try {
      const value = await new Promise((resolve, reject) => wx.scanCode({ scanType: ['qrCode'], success: resolve, fail: reject }))
      await this.resolve(value.result, value.path)
    } catch (error) {
      if (!String(error.errMsg || '').includes('cancel')) this.setData({ error: error.message || '扫码失败，请允许相机权限或输入完整库位编号' })
    } finally { this.setData({ locating: false }) }
  },
  cancelBackgroundLoad() {
    // A direct lookup or retry owns the next stock update, even if the tab refresh finishes later.
    if (this._checking && !this.data.loading) {
      this._version++
      this._checking = false
    }
  },
  validate() {
    const { selected, mode, quantity } = this.data
    if (!selected) throw new Error('请先扫描或选择' + this.data.slotLabel)
    if (selected.warehouseId !== getApp().warehouse.id) throw new Error('所选库位不属于当前仓库，请重新选择')
    if (!selected.active) throw new Error('该库位已停用')
    if (!selected.productId) throw new Error('该库位尚未绑定商品，请在电脑端货架管理中绑定')
    if (mode === 'IN' && !selected.productActive) throw new Error('商品已停用，无法入库')
    const isWeight = this.data.fish || isWeightItem(selected)
    const value = quantityInput(quantity, this._preference, isWeight, this.data.inputUnit)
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
      this.setData({ preview: weightText(after, this._preference, this.data.selected.unit, this.data.selected.measureType),
        previewPieces: this.data.fish ? pieceText(this.data.selected.pieceCount + (this.data.mode === 'IN' ? 1 : -1) * Number(this.data.pieceCount)) : '', validation: '' })
    } catch (error) { this.setData({ preview: '', previewPieces: '', validation: error.message }) }
  },
  async submit() {
    if (this.locked() || this.data.loading) return
    if (this._checking) { wx.showToast({ title: '正在更新库存，请稍后确认', icon: 'none' }); return }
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
    if (this.data.busy || this.data.loading || !this.data.pending) return
    this.cancelBackgroundLoad()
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
      const preference = (app.preferences && app.preferences.weightUnit) || 'JIN'
      const slots = this.data.slots.map(slot => slot.id === selected.id ? slotView(selected, preference) : slot)
      this.setData({ pending: null, result: { documentNo: result.documentNo,
        amount: weightText(change.afterQty, preference, selected.unit, selected.measureType), pieces: pieceText(change.afterPieces) },
        selected: slotView(selected, preference), slots, options: slots, query: '',
        quantity: '', pieceCount: '', note: '', noteExpanded: false, preview: '', previewPieces: '', validation: '' })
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
