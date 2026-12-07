const { api } = require('../../utils/api')
const { guard, openHistory, shareAppEntry } = require('../../utils/page')
const { weightText, convertedWeightText, slotView, pieceText, unitPriceText } = require('../../utils/model')

const compareName = (a, b) => a.localeCompare(b, 'zh-CN')
const sortFields = [
  { key: 'name', label: '规格名' },
  { key: 'headCount', label: '头数' },
  { key: 'quantity', label: '重量' },
]

function compareSpecs(a, b, field, descending) {
  const direction = descending ? -1 : 1
  // Compare the original weights before converting them to g or kg for display.
  const byHeads = Number(a.headCount) - Number(b.headCount)
  const byWeight = Number(a.quantity) - Number(b.quantity)
  if (field === 'quantity' && byWeight) return direction * byWeight
  if (field === 'headCount' && byHeads) return direction * byHeads
  const bySpec = compareName(a.variety || a.name, b.variety || b.name) || byHeads
  return (field === 'name' ? direction * bySpec : bySpec) || a.id - b.id
}

const initialData = () => ({
  countSlot: null, countBusy: false, countForm: { pieceCount: '', note: '' }, loading: true, refreshing: false, error: '',
  tab: 'slot', query: '', shelf: '', shelfIndex: 0, shelves: [{ id: '', name: '全部货架' }], lowOnly: false, stockState: 'ALL',
  varieties: ['全部品种'], varietyIndex: 0, sortFields, sortField: 'name', descending: false,
  expandedId: null, scrollTop: 0, shown: [], count: 0, hasMore: false,
})

Page({
  onShareAppMessage: shareAppEntry,
  data: initialData(),
  resetView() {
    this._products = this._slots = this._filtered = null
    this._scrollTop = 0
    this.setData(initialData())
  },
  countInput(event) { this.setData({ ['countForm.' + event.currentTarget.dataset.field]: event.detail.value }) },
  count(event) {
    const slot = (this._slots || []).find(row => row.id === Number(event.currentTarget.dataset.id))
    if (slot && slot.productId && this.data.fish) this.setData({ countSlot: slot, countForm: { pieceCount: slot.pieceCount == null ? '' : String(slot.pieceCount), note: '' }, error: '' })
  },
  cancelCount() { if (!this.data.countBusy) this.setData({ countSlot: null }) },
  async saveCount() {
    if (this.data.countBusy || !this.data.countSlot) return
    const slot = this.data.countSlot
    const app = getApp()
    if (slot.warehouseId !== app.warehouse.id) { this.setData({ countSlot: null, error: '仓库已切换，请重新选择格子' }); return }
    if (app._stockBusy) { this.setData({ error: '正在处理库存操作，请稍后重试' }); return }
    const raw = this.data.countForm.pieceCount.trim()
    const pieces = Number(raw)
    if (!/^\d+$/.test(raw) || !Number.isSafeInteger(pieces) || pieces < 0 || pieces > 2147483647 || !this.data.countForm.note.trim()) { this.setData({ error: '请填写整数个数和盘点说明' }); return }
    this.setData({ countBusy: true, error: '' })
    app._stockBusy = true
    try {
      await api('/slots/' + slot.id + '/piece-count', { productId: slot.productId, pieceCount: pieces, expectedQuantity: slot.quantity, expectedPieceCount: slot.pieceCount, note: this.data.countForm.note.trim() }, 'PUT')
      this.setData({ countSlot: null }); await this.load()
    } catch (error) { this.setData({ error: error.message }) }
    finally { app._stockBusy = false; this.setData({ countBusy: false }) }
  },
  onShow() { this.load() },
  async onPullDownRefresh() {
    this.setData({ refreshing: true })
    try { await this.load() } finally { this.setData({ refreshing: false }); wx.stopPullDownRefresh() }
  },
  async load() {
    const version = this._version = (this._version || 0) + 1
    const app = await guard(this, 'inventory', true)
    if (!app || version !== this._version) return
    if (this.data.countSlot) this.setData({ countSlot: null })
    if (app.lowStockWarehouse === app.warehouse.id) {
      app.lowStockWarehouse = null
      this.setData({ tab: 'product', lowOnly: true, query: '', varietyIndex: 0 })
      if (this._products) this.filter()
    }
    try {
      const [products, slots, shelves] = await Promise.all([api('/products'), api('/slots'), api('/shelves')])
      if (version !== this._version) return
      const preference = (app.preferences && app.preferences.weightUnit) || 'JIN'
      this._products = products.map(product => Object.assign({}, product, {
        amount: weightText(product.quantity, preference, product.unit, product.measureType),
        convertedWeight: convertedWeightText(product.quantity, product, preference),
        warning: product.warningLevel === null ? '未设置' : weightText(product.warningLevel, preference, product.unit, product.measureType),
        low: product.active && product.warningLevel !== null && product.quantity < product.warningLevel,
        pieces: pieceText(product.pieceCount),
        unitPriceLabel: unitPriceText(product.unitPrice, preference, product.unit, product.measureType),
      }))
      const shelfNames = new Map(shelves.map(shelf => [shelf.id, shelf.name]))
      this._slots = slots.map(slot => Object.assign(slotView(slot, preference), { shelfName: shelfNames.get(slot.shelfId) || '' }))
      const choices = [{ id: '', name: '全部货架' }].concat(shelves.map(shelf => Object.assign({}, shelf, {
        slotCount: slots.filter(slot => slot.shelfId === shelf.id).length,
      })))
      const index = Math.max(0, choices.findIndex(shelf => shelf.id === this.data.shelf))
      const selected = this.data.varietyIndex ? this.data.varieties[this.data.varietyIndex] : ''
      const names = this.data.fish ? [...new Set(products.map(row => row.variety).filter(Boolean))].sort(compareName) : []
      const varieties = ['全部品种', ...names]
      this.setData({ error: '', shelves: choices, shelfIndex: index, shelf: choices[index].id,
        varieties, varietyIndex: names.indexOf(selected) + 1 })
      this.filter(true)
    } catch (error) {
      if (version !== this._version) return
      if (error.status === 401 || error.status === 403) this.resetView()
      this.setData({ error: this._products ? '库存刷新失败，显示上次数据。' + error.message : error.message })
    }
    finally { if (version === this._version) this.setData({ loading: false }) }
  },
  tab(event) { this.setData({ tab: event.currentTarget.dataset.tab }); this.filter() },
  search(event) { this.setData({ query: event.detail.value }); this.filter() },
  low(event) { this.setData({ lowOnly: event.detail.value }); this.filter() },
  variety(event) {
    this.setData({ varietyIndex: Number(event.detail.value) })
    this.filter()
  },
  sortSpecs(event) {
    const sortField = event.currentTarget.dataset.field
    if (!sortFields.some(field => field.key === sortField)) return
    const descending = sortField === this.data.sortField ? !this.data.descending : sortField === 'quantity'
    this.setData({ sortField, descending })
    this.filter()
  },
  shelf(event) { const index = Number(event.detail.value); this.setData({ shelf: this.data.shelves[index].id, shelfIndex: index }); this.filter() },
  chooseShelf(event) { this.shelf({ detail: { value: event.currentTarget.dataset.index } }) },
  state(event) { this.setData({ stockState: event.currentTarget.dataset.state }); this.filter() },
  clearSearch() { this.setData({ query: '' }); this.filter() },
  expand(event) {
    const id = Number(event.currentTarget.dataset.id)
    this.setData({ expandedId: this.data.expandedId === id ? null : id })
  },
  scrolled(event) { this._scrollTop = event.detail.scrollTop },
  filter(keepPosition = false) {
    const { tab, query, shelf, lowOnly, stockState, fish, varieties, varietyIndex, sortField, descending } = this.data
    const specs = tab === 'product' && fish
    const variety = specs && varietyIndex ? varieties[varietyIndex] : ''
    const text = query.trim().toLowerCase()
    const rows = (tab === 'slot' ? this._slots || [] : this._products || []).filter(row =>
      (tab !== 'slot' || !shelf || row.shelfId === shelf) &&
      (tab !== 'slot' || stockState === 'ALL' ||
        (stockState === 'STOCKED' && row.quantity > 0) ||
        (stockState === 'BOUND' && row.productId && row.quantity === 0) ||
        (stockState === 'EMPTY' && !row.productId)) &&
      (tab !== 'product' || !lowOnly || row.low) &&
      (!variety || row.variety === variety) &&
      (!text || [row.name, row.productName, row.sku, row.code, row.shelfCode, row.shelfName, row.variety, row.headCount]
        .some(value => String(value || '').toLowerCase().includes(text))))
    if (specs) rows.sort((a, b) => compareSpecs(a, b, sortField, descending))
    this._filtered = rows
    const limit = keepPosition ? Math.max(40, this.data.shown.length) : 40
    const shown = rows.slice(0, limit)
    const expandedId = keepPosition && shown.some(row => row.id === this.data.expandedId) ? this.data.expandedId : null
    const update = { count: rows.length, shown, hasMore: rows.length > limit, expandedId }
    if (keepPosition) this.setData(update)
    else this.setData({ ...update, scrollTop: this._scrollTop || 0 }, () => this.setData({ scrollTop: 0 }))
  },
  onReachBottom() { this.more() },
  more() {
    const limit = this.data.shown.length + 40
    this.setData({ shown: (this._filtered || []).slice(0, limit), hasMore: (this._filtered || []).length > limit })
  },
  operation(event) { getApp().openOperation({ slotId: event.currentTarget.dataset.id, mode: event.currentTarget.dataset.mode }) },
  history(event) {
    openHistory(event.currentTarget.dataset.id)
  },
})
