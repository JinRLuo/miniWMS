<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Check, RotateCcw, Upload } from 'lucide-vue-next'
import { errorMessage } from '../api'
import { defaultName, defaultLogo, type Branding, type BrandingUpdate } from '../branding'

const props = defineProps<{
  branding: Branding
  logo: string
  save: (update: BrandingUpdate) => Promise<void>
}>()
const name = ref(props.branding.name)
const fileInput = ref<HTMLInputElement>()
const upload = ref('')
const removeLogo = ref(false)
const busy = ref(false)
const saved = ref(false)
const error = ref('')
const preview = computed(() => upload.value || (removeLogo.value ? defaultLogo : props.logo))
const changed = computed(() => name.value.trim() !== props.branding.name || !!upload.value || removeLogo.value)

watch(() => props.branding, (current, before) => {
  if (name.value === before.name) name.value = current.name
})
watch([name, upload, removeLogo], () => { saved.value = false; error.value = '' }, { flush: 'sync' })

async function selectFile(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file || busy.value) return
  saved.value = false
  error.value = ''
  if (!['image/png', 'image/jpeg', 'image/webp'].includes(file.type) || file.size > 5 * 1024 * 1024) {
    error.value = '请选择不超过 5 MB 的 PNG、JPG 或 WebP 图片'
    return
  }
  busy.value = true
  const url = URL.createObjectURL(file)
  try {
    const image = new Image()
    image.src = url
    await image.decode()
    const scale = Math.min(1, 256 / Math.max(image.naturalWidth, image.naturalHeight))
    const canvas = document.createElement('canvas')
    canvas.width = Math.max(1, Math.round(image.naturalWidth * scale))
    canvas.height = Math.max(1, Math.round(image.naturalHeight * scale))
    const context = canvas.getContext('2d')
    if (!context) throw new Error()
    context.imageSmoothingQuality = 'high'
    context.drawImage(image, 0, 0, canvas.width, canvas.height)
    upload.value = canvas.toDataURL('image/png')
    removeLogo.value = false
  } catch {
    error.value = '无法读取图片，请重新选择'
  } finally {
    URL.revokeObjectURL(url)
    busy.value = false
  }
}

function resetLogo() {
  upload.value = ''
  removeLogo.value = !!props.branding.logoUrl
}

async function submit() {
  if (busy.value || !changed.value) return
  const trimmed = name.value.trim()
  if (!trimmed) { error.value = '请填写软件名称'; return }
  busy.value = true
  error.value = ''
  try {
    await props.save({ name: trimmed, logoPng: upload.value.split(',')[1], removeLogo: removeLogo.value })
    name.value = trimmed
    upload.value = ''
    removeLogo.value = false
    saved.value = true
  } catch (e) { error.value = errorMessage(e) }
  finally { busy.value = false }
}
</script>

<template>
  <section class="panel preferences-panel">
    <div class="panel-head">
      <div><h2>软件名称与 Logo</h2><p>所有仓库共用，登录前也会展示。网页刷新或小程序回到前台后同步。</p></div>
    </div>
    <form class="form-stack" @submit.prevent="submit">
      <fieldset :disabled="busy">
        <div class="brand brand-preview">
          <span class="brand-icon"><img class="brand-logo" :src="preview" alt="Logo 预览"></span>
          <strong>{{ name.trim() || defaultName }}</strong>
        </div>
        <label class="field">软件名称
          <input v-model="name" required maxlength="32" :placeholder="defaultName" autocomplete="off">
          <small>最多 32 个字符，建议使用商家简称。</small>
        </label>
        <div class="field">软件 Logo
          <div class="logo-actions">
            <input ref="fileInput" type="file" hidden accept="image/png,image/jpeg,image/webp" @change="selectFile">
            <button type="button" class="secondary" @click="fileInput?.click()"><Upload :size="16" />上传 Logo</button>
            <button v-if="upload || (!removeLogo && branding.logoUrl)" type="button" class="text-button" @click="resetLogo">使用默认 Logo</button>
          </div>
          <small>支持 PNG、JPG、WebP，最大 5 MB。建议使用正方形图片。</small>
        </div>
      </fieldset>
      <p v-if="error" class="error" role="alert">{{ error }}</p>
      <div class="preferences-actions">
        <span v-if="saved" class="preferences-saved" role="status"><Check :size="17" />已保存</span>
        <button type="button" class="text-button" :disabled="busy" @click="name = defaultName; resetLogo()"><RotateCcw :size="15" />恢复默认</button>
        <button class="primary" :disabled="busy || !changed">保存设置</button>
      </div>
    </form>
  </section>
</template>

<style scoped>
.brand-preview { background: var(--sidebar); color: #edfff7; padding: 20px; border-radius: 12px; }
.logo-actions { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
</style>
