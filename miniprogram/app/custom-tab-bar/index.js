const { openHistory } = require('../utils/page')
const tabs = [
  { key: 'home', text: '工作台', icon: 'home' },
  { key: 'operations', text: '出入库', icon: 'operations' },
  { key: 'inventory', text: '库存', icon: 'inventory', admin: true },
  { key: 'history', text: '记录', icon: 'history' },
]
Component({
  data: { selected: '', tabs: tabs.filter(tab => !tab.admin) },
  lifetimes: {
    attached() {
      const pages = getCurrentPages()
      const current = pages[pages.length - 1]
      const tab = tabs.find(item => current && current.route === 'pages/' + item.key + '/index')
      const user = getApp().user
      this.update(tab ? tab.key : '', user && user.role)
    },
  },
  methods: {
    update(selected, role) {
      const admin = role === 'ADMIN'
      if (this.data.selected === selected && this.data.tabs.some(tab => tab.admin) === admin) return
      this.setData({ selected, tabs: tabs.filter(tab => !tab.admin || admin) })
    },
    switchTab(event) {
      const key = event.currentTarget.dataset.key
      if (!this.data.tabs.some(tab => tab.key === key)) return
      if (key === 'history') return openHistory()
      if (key !== this.data.selected) wx.switchTab({ url: '/pages/' + key + '/index' })
    },
  },
})
