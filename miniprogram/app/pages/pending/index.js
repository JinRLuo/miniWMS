const { api } = require('../../utils/api')
const { weightText } = require('../../utils/model')
const { shareAppEntry } = require('../../utils/page')

Page({
  onShareAppMessage: shareAppEntry,
  data: { loading: true, busy: false, error: '', accountId: '', name: '', showAccess: false, tab: 'product', demo: null },
  onShow() { return this.refresh() },
  async onPullDownRefresh() { try { await this.refresh() } finally { wx.stopPullDownRefresh() } },
  toggleAccess() { this.setData({ showAccess: !this.data.showAccess }) },
  selectTab(event) { this.setData({ tab: event.currentTarget.dataset.tab }) },
  async refresh() {
    if (this.data.busy) return
    this.setData({ busy: true, error: '' })
    try {
      const app = getApp()
      const user = await app.refreshAccess()
      if (user.approved !== false && (app.warehouse || app.webLoginTicket)) { wx.reLaunch({ url: app.destination() }); return }
      this.setData({ accountId: user.id, name: user.displayName })
      const { warehouse, products, shelves, slots } = await api('/auth/wechat/demo-warehouse')
      this.setData({ demo: {
        name: warehouse.name,
        products: products.map(product => ({ ...product,
          amount: weightText(product.quantity, 'JIN', product.unit),
          low: product.warningLevel != null && product.quantity < product.warningLevel,
        })),
        shelves: shelves.map(shelf => ({ ...shelf,
          slots: slots.filter(slot => slot.shelfId === shelf.id).map(slot => ({ ...slot,
            amount: slot.productId ? weightText(slot.quantity, 'JIN', slot.unit) : '',
          })),
        })),
      } })
    } catch (error) { this.setData({ error: error.message }) }
    finally { this.setData({ loading: false, busy: false }) }
  },
})
