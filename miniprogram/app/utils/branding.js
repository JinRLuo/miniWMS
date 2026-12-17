const { baseUrl } = require('../config')
const defaultLogo = '/assets/brand-logo.png'
const cacheKey = 'wms:branding:' + baseUrl
let current = { name: '小满库存助手', logo: defaultLogo }
let loading

function parseBranding(data) {
  if (!data || typeof data.name !== 'string' || !data.name.trim() || data.name.length > 32) return null
  const custom = /^\/api\/branding\/logo\.png\?v=[a-f0-9-]+$/.test(data.logoUrl)
  return { name: data.name, logo: custom ? baseUrl + data.logoUrl : defaultLogo }
}

try { current = parseBranding(wx.getStorageSync(cacheKey)) || current } catch (_) {}

// Public branding must never delay WeChat authentication or change the session cookies.
function refreshBranding() {
  if (loading) return loading
  loading = new Promise(resolve => {
    wx.request({
      url: baseUrl + '/api/branding', method: 'GET', timeout: 5000,
      success(response) {
        const next = response.statusCode === 200 && parseBranding(response.data)
        if (next && (next.name !== current.name || next.logo !== current.logo)) {
          current = next
          try { wx.setStorageSync(cacheKey, response.data) } catch (_) {}
        }
        resolve()
      },
      fail: resolve,
    })
  }).catch(() => {}).finally(() => { loading = null })
  return loading
}

function showBranding(page, navigationTitle = false) {
  function apply() {
    if (navigationTitle) wx.setNavigationBarTitle({ title: current.name })
    else page.setData({ brand: { ...current } })
  }
  const previous = current
  apply()
  if (loading) loading.then(() => {
    if (previous === current) return
    const pages = getCurrentPages()
    if (pages[pages.length - 1] === page) apply()
  })
}

function logoFailed() {
  if (this.data.brand.logo !== defaultLogo) this.setData({ 'brand.logo': defaultLogo })
}

module.exports = { getBranding: () => current, refreshBranding, showBranding, logoFailed }
