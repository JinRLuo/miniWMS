const { getBranding } = require('./branding')
const storageSlotLabels = { FLOOR_STACK: '地堆位', PALLET: '托盘位', SHELF_LAYER: '货架层', GRID_RACK: '格子' }
function warehouseData(app) {
  const warehouse = app.warehouse || {}
  const fish = warehouse.type === 'FISH_MAW'
  const storageType = warehouse.defaultStorageType || (fish ? 'GRID_RACK' : 'SHELF_LAYER')
  return { currentWarehouse: warehouse, warehouses: app.warehouses || [], fish,
    slotLabel: storageSlotLabels[storageType] || '库位', productLabel: fish ? '规格' : '商品' }
}
// A tab can keep its rendered data only while the same account has the same access.
function syncAccess(page, app) {
  const user = app && app.user
  const key = user && user.approved !== false && app.warehouse
    ? [user.id, user.role, app.warehouse.id].join(':') : null
  if (page._access && page._access !== key && page.resetView) page.resetView()
  page._access = key
}
async function guard(page, selected, admin = false) {
  try {
    const app = getApp()
    // Selection belongs to navigation, even when the page cannot load its data.
    const bar = selected && page.getTabBar && page.getTabBar()
    if (bar) bar.update(selected, app.user && app.user.role)
    if (selected) syncAccess(page, app)
    await app.ready()
    if (selected) syncAccess(page, app)
    if (app.user.approved === false || (selected && !app.warehouse)) {
      app.openPending(app.user.approved === false)
      return null
    }
    if (admin && app.user.role !== 'ADMIN') {
      wx.switchTab({ url: '/pages/home/index' })
      return null
    }
    if (bar) bar.update(selected, app.user.role)
    if (page._warehouse !== app.warehouse || page._warehouses !== app.warehouses ||
        !page.data.currentWarehouse || (app.warehouse && page.data.currentWarehouse.id !== app.warehouse.id)) {
      page.setData(warehouseData(app))
      page._warehouse = app.warehouse
      page._warehouses = app.warehouses
    }
    return app
  } catch (error) {
    if (selected) syncAccess(page, null)
    page.setData({ error: error.message, loading: false })
    return null
  }
}
function openHistory(slotId = '') {
  getApp().historySlot = slotId
  const pages = getCurrentPages()
  const current = pages[pages.length - 1]
  if (current && current.route === 'pages/history/index') return current.initialize()
  wx.switchTab({ url: '/pages/history/index' })
}
function shareAppEntry() {
  const brand = getBranding()
  return { path: '/pages/login/index', title: brand.name, imageUrl: brand.logo }
}
module.exports = { guard, warehouseData, openHistory, syncAccess, shareAppEntry }
