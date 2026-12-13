<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Download, Printer, RectangleHorizontal, RectangleVertical } from 'lucide-vue-next'
import { api, errorMessage } from '../api'
import { defaultLabel, labelImage, labelPaper, loadWechatLabels, orientLabel, type LabelSettings } from '../label-print'
import type { Slot } from '../model'
import LabelPage from './LabelPage.vue'

const props = defineProps<{ slots: Slot[] }>()
defineEmits<{ close: [] }>()

const storageKey = 'wms:label-print'
function loadSettings(): LabelSettings {
  try {
    const saved = JSON.parse(localStorage.getItem(storageKey) || 'null')
    if (saved && ['label', 'a4'].includes(saved.mode) && typeof saved.landscape === 'boolean'
      && typeof labelPaper({ ...saved, mode: 'label' }) !== 'string')
      return { ...saved, codeType: saved.codeType === 'h5' ? 'h5' : 'wechat' }
  } catch { /* Storage may be unavailable in private browsing. */ }
  return { ...defaultLabel }
}

const settings = ref(loadSettings())
watch(() => [settings.value.width, settings.value.height], ([width, height]) => {
  if (width && height && width !== height) settings.value.landscape = width > height
})
const paper = computed(() => labelPaper(settings.value))
const printSheet = ref<HTMLDivElement>()
const printing = ref(false)
const error = ref('')
const images = ref(new Map<number, string>())
const wechat = computed(() => settings.value.codeType === 'wechat')
const labels = computed(() => props.slots.flatMap(slot => {
  const image = labelImage(slot.id, settings.value.codeType, images.value)
  return image ? [{ slot, image }] : []
}))
const ready = computed(() => props.slots.length > 0 && labels.value.length === props.slots.length)
const retry = ref(0)
const loadError = ref('')
watch([wechat, retry, () => props.slots], async ([useWechat], _, onCleanup) => {
  loadError.value = error.value = ''
  if (!useWechat) return
  let cancelled = false
  onCleanup(() => { cancelled = true })
  try {
    await loadWechatLabels(props.slots.map(slot => slot.id), images.value,
      async id => (await api<{ png: string }>('/slots/' + id + '/qrcode', {})).png, () => cancelled)
  } catch (cause) {
    if (!cancelled) loadError.value = errorMessage(cause)
  }
}, { immediate: true })

async function print() {
  if (printing.value || !ready.value || !printSheet.value || typeof paper.value === 'string') return
  printing.value = true
  error.value = ''
  try {
    const sheet = printSheet.value
    await Promise.all([...sheet.querySelectorAll('img')].map(image => image.decode()))
    if (!sheet.isConnected) return
    try { localStorage.setItem(storageKey, JSON.stringify(settings.value)) } catch { /* Printing still works without storage. */ }
    window.print()
  } catch {
    error.value = '二维码加载或打印失败，请重新打开标签后再打印。'
  } finally {
    printing.value = false
  }
}
</script>

<template>
  <fieldset class="label-settings" :disabled="printing">
    <div class="label-options">
      <div class="tabs compact" role="group" aria-label="二维码类型">
        <button :aria-pressed="wechat" :class="{ selected: wechat }" @click="settings.codeType = 'wechat'">微信方形码</button>
        <button :aria-pressed="!wechat" :class="{ selected: !wechat }" @click="settings.codeType = 'h5'">普通网页码</button>
      </div>
      <small>{{ wechat ? '微信扫一扫进入小程序，也可在小程序内扫码。首次生成后保存，补打直接复用。' : '微信扫一扫打开 H5 网页，也可在小程序内扫码。' }}</small>
    </div>
    <div class="label-options">
      <div class="tabs compact" role="group" aria-label="纸张类型">
        <button :aria-pressed="settings.mode === 'label'" :class="{ selected: settings.mode === 'label' }" @click="settings.mode = 'label'">自定义标签纸</button>
        <button :aria-pressed="settings.mode === 'a4'" :class="{ selected: settings.mode === 'a4' }" @click="settings.mode = 'a4'">A4</button>
      </div>
      <div class="tabs compact" role="group" aria-label="打印方向">
        <button :aria-pressed="!settings.landscape" :class="{ selected: !settings.landscape }" @click="settings = orientLabel(settings, false)"><RectangleVertical :size="16" /> 竖排</button>
        <button :aria-pressed="settings.landscape" :class="{ selected: settings.landscape }" @click="settings = orientLabel(settings, true)"><RectangleHorizontal :size="16" /> 横排</button>
      </div>
      <button v-if="settings.mode === 'label'" class="text-button" @click="settings = { ...defaultLabel, codeType: settings.codeType }">恢复 30 × 40 mm</button>
    </div>
    <div v-if="settings.mode === 'label'" class="label-fields">
      <label class="field">纸宽（mm）<input v-model.number="settings.width" type="number" min="5" max="500" step="0.1"></label>
      <label class="field">纸高（mm）<input v-model.number="settings.height" type="number" min="5" max="500" step="0.1"></label>
      <label class="field">外边距（mm）<input v-model.number="settings.margin" type="number" min="0" step="0.1"></label>
      <label class="field">图文间距（mm）<input v-model.number="settings.gap" type="number" min="0" step="0.1"></label>
    </div>
    <p v-if="typeof paper === 'string'" class="inline-error" role="alert">{{ paper }}</p>
    <small v-else>打印预览应为 {{ paper.width }} × {{ paper.height }} mm（{{ paper.landscape ? '横排' : '竖排' }}）。请选择相同纸张，缩放 100%，无边距，关闭页眉和页脚。</small>
  </fieldset>
  <p v-if="loadError" class="error panel-message" role="alert">
    {{ loadError }} 可重试或切换到普通网页码。
    <button class="text-button" @click="retry++">重试</button>
  </p>
  <p v-else-if="wechat && !ready" class="panel-message" role="status">正在准备微信方形码（{{ labels.length }}/{{ slots.length }}）…</p>
  <template v-if="typeof paper !== 'string' && ready">
    <div class="label-grid">
      <article v-for="{ slot, image } in labels" :key="slot.id" class="label-preview" :style="{ maxWidth: Math.min(320, 260 * paper.width / paper.height) + 'px' }">
        <LabelPage :paper="paper" :slot="slot" :image="image" />
        <a class="text-button" :href="image" :download="slot.code + (wechat ? '-wechat.png' : '.png')"><Download :size="15" /> 下载二维码</a>
      </article>
    </div>
    <Teleport to="head">
      <component :is="'style'" media="print">{{ '@page { size: ' + paper.width + 'mm ' + paper.height + 'mm; margin: 0; }' }}</component>
    </Teleport>
    <Teleport to="body">
      <div ref="printSheet" class="qr-print-sheet" aria-hidden="true" :style="{ width: paper.width + 'mm', '--paper-height': paper.height + 'mm' }">
        <LabelPage v-for="{ slot, image } in labels" :key="slot.id" :paper="paper" :slot="slot" :image="image" class="qr-print-page" />
      </div>
    </Teleport>
  </template>
  <p v-if="error" class="error panel-message" role="alert">{{ error }}</p>
  <div class="dialog-foot">
    <small>共 {{ slots.length }} 张，每张一个库位</small>
    <button class="secondary" @click="$emit('close')">关闭</button>
    <button class="primary" :disabled="printing || typeof paper === 'string' || !ready" @click="print"><Printer :size="17" /> {{ printing ? '正在准备…' : '打印标签' }}</button>
  </div>
</template>

<style scoped>
.label-settings { display: grid; gap: 12px; border: 0; margin: 0; padding: 16px 20px; min-width: 0; }
.label-options { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
.label-options > .text-button { margin-left: auto; }
.label-fields { display: grid; grid-template-columns: repeat(auto-fit, minmax(130px, 1fr)); gap: 12px; }
.label-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(170px, 1fr)); gap: 15px; padding: 18px; justify-items: center; background: #f0f4f2; }
.label-preview { width: 100%; display: grid; justify-items: center; align-content: start; gap: 8px; }
.label-preview .label-page { box-shadow: 0 1px 5px #10332720; }
.dialog-foot { position: sticky; bottom: 0; flex-wrap: wrap; }
.dialog-foot small { margin-right: auto; }
</style>
