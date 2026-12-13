<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Download, Printer, RectangleHorizontal, RectangleVertical } from 'lucide-vue-next'
import { defaultLabel, labelPaper, orientLabel, type LabelSettings } from '../label-print'
import type { Slot } from '../model'
import LabelPage from './LabelPage.vue'

defineProps<{ slots: Slot[] }>()
defineEmits<{ close: [] }>()

const storageKey = 'wms:label-print'
function loadSettings(): LabelSettings {
  try {
    const saved = JSON.parse(localStorage.getItem(storageKey) || 'null')
    if (saved && ['label', 'a4'].includes(saved.mode) && typeof saved.landscape === 'boolean'
      && typeof labelPaper({ ...saved, mode: 'label' }) !== 'string') return saved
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

async function print() {
  if (printing.value || !printSheet.value || typeof paper.value === 'string') return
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
      <div class="tabs compact" role="group" aria-label="纸张类型">
        <button :aria-pressed="settings.mode === 'label'" :class="{ selected: settings.mode === 'label' }" @click="settings.mode = 'label'">自定义标签纸</button>
        <button :aria-pressed="settings.mode === 'a4'" :class="{ selected: settings.mode === 'a4' }" @click="settings.mode = 'a4'">A4</button>
      </div>
      <div class="tabs compact" role="group" aria-label="打印方向">
        <button :aria-pressed="!settings.landscape" :class="{ selected: !settings.landscape }" @click="settings = orientLabel(settings, false)"><RectangleVertical :size="16" /> 竖排</button>
        <button :aria-pressed="settings.landscape" :class="{ selected: settings.landscape }" @click="settings = orientLabel(settings, true)"><RectangleHorizontal :size="16" /> 横排</button>
      </div>
      <button v-if="settings.mode === 'label'" class="text-button" @click="settings = { ...defaultLabel }">恢复 30 × 40 mm</button>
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
  <template v-if="typeof paper !== 'string'">
    <div class="label-grid">
      <article v-for="slot in slots" :key="slot.id" class="label-preview" :style="{ maxWidth: Math.min(320, 260 * paper.width / paper.height) + 'px' }">
        <LabelPage :paper="paper" :slot="slot" />
        <a class="text-button" :href="'/api/slots/' + slot.id + '/qrcode'" :download="slot.code + '.png'"><Download :size="15" /> 下载二维码</a>
      </article>
    </div>
    <Teleport to="head">
      <component :is="'style'" media="print">{{ '@page { size: ' + paper.width + 'mm ' + paper.height + 'mm; margin: 0; }' }}</component>
    </Teleport>
    <Teleport to="body">
      <div ref="printSheet" class="qr-print-sheet" aria-hidden="true" :style="{ width: paper.width + 'mm', '--paper-height': paper.height + 'mm' }">
        <LabelPage v-for="slot in slots" :key="slot.id" :paper="paper" :slot="slot" class="qr-print-page" />
      </div>
    </Teleport>
  </template>
  <p v-if="error" class="error panel-message" role="alert">{{ error }}</p>
  <div class="dialog-foot">
    <small>共 {{ slots.length }} 张，每张一个库位</small>
    <button class="secondary" @click="$emit('close')">关闭</button>
    <button class="primary" :disabled="printing || typeof paper === 'string' || !slots.length" @click="print"><Printer :size="17" /> {{ printing ? '正在准备…' : '打印标签' }}</button>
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
