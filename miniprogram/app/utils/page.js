function warehouseData(app) {
  const warehouse = app.warehouse || {}
  const fish = warehouse.type === 'FISH_MAW'
  return { currentWarehouse: warehouse, warehouses: app.warehouses || [], fish,
    slotLabel: fish ? '格子' : '货架层', productLabel: fish ? '规格' : '商品' }
}
async function guard(page, selected, admin = false) {
  try {
    const app = getApp()
    // Selection belongs to navigation, even when the page cannot load its data.
    const bar = selected && page.getTabBar && page.getTabBar()
    if (bar) bar.update(selected, app.user && app.user.role)
    await app.ready()
    if (app.user.approved === false || (selected && !app.warehouse)) {
      app.openPending(app.user.approved === false)
      return null
    }
    if (admin && app.user.role !== 'ADMIN') {
      wx.switchTab({ url: '/pages/home/index' })
      return null
    }
    if (bar) bar.update(selected, app.user.role)
    page.setData(warehouseData(app))
    return app
  } catch (error) {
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
module.exports = { guard, warehouseData, openHistory }
