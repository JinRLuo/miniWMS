import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { api, errorMessage } from './api'

export interface Branding { name: string; logoUrl: string | null }
export interface BrandingUpdate { name: string; logoPng?: string; removeLogo: boolean }
export const defaultName = '小满库存助手'
export const defaultLogo = '/brand-logo.png'
const cacheKey = 'wms:branding'

function validBranding(value: Branding | null) {
  return typeof value?.name === 'string' && !!value.name.trim() && value.name.length <= 32 &&
    (value.logoUrl === null || /^\/api\/branding\/logo\.png\?v=[a-f0-9-]+$/.test(value.logoUrl))
}

export function useBranding() {
  const branding = ref<Branding>({ name: defaultName, logoUrl: null })
  const brandingReady = ref(false)
  const brandingError = ref('')
  const failedLogo = ref('')
  const logo = computed(() => branding.value.logoUrl && branding.value.logoUrl !== failedLogo.value
    ? branding.value.logoUrl : defaultLogo)
  let revision = 0

  function logoFailed(event: Event) {
    const src = (event.target as HTMLImageElement).getAttribute('src')
    if (src && src !== defaultLogo) failedLogo.value = src
  }

  watch([branding, logo], ([{ name }, src]) => {
    document.title = name + ' · 仓储工作台'
    document.querySelectorAll<HTMLMetaElement>('meta[name="application-name"], meta[name="apple-mobile-web-app-title"]')
      .forEach(meta => { meta.content = name })
    document.querySelectorAll<HTMLLinkElement>('link[rel="icon"], link[rel="apple-touch-icon"]')
      .forEach(link => { link.href = src })
  })

  // Use the last public brand for the splash, but only allow edits after the server responds.
  try {
    const cached = JSON.parse(localStorage.getItem(cacheKey) || 'null')
    if (validBranding(cached)) branding.value = cached
  } catch { /* Storage may be unavailable. */ }

  function applyBranding(result: Branding) {
    if (!validBranding(result)) throw new Error('无法读取软件设置，请重试')
    if (branding.value.name !== result.name || branding.value.logoUrl !== result.logoUrl) {
      branding.value = result
      try { localStorage.setItem(cacheKey, JSON.stringify(result)) } catch { /* Keep the in-memory settings. */ }
    }
    failedLogo.value = ''
    brandingReady.value = true
  }

  async function refreshBranding() {
    const request = ++revision
    brandingError.value = ''
    try {
      const result = await api<Branding>('/branding')
      if (request !== revision) return
      applyBranding(result)
    } catch (error) {
      if (request === revision && !brandingReady.value) brandingError.value = errorMessage(error)
    }
  }

  async function saveBranding(update: BrandingUpdate) {
    const result = await api<Branding>('/admin/branding', update, 'PUT')
    revision++
    applyBranding(result)
  }

  onMounted(() => {
    void refreshBranding()
    window.addEventListener('focus', refreshBranding)
  })
  onBeforeUnmount(() => window.removeEventListener('focus', refreshBranding))
  return { branding, brandingReady, brandingError, logo, logoFailed, refreshBranding, saveBranding }
}
