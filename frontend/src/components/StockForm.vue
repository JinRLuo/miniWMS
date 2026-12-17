<script setup lang="ts">
import { computed, defineAsyncComponent, onBeforeUnmount, ref, watch } from 'vue'
import { ArrowDownLeft, ArrowLeftRight, ArrowUpRight, Check, PackageCheck } from 'lucide-vue-next'
import { api, ApiError, errorMessage } from '../api'
import { includes, isWeightItem, requestId, decimal, pieceText, warehouseSlotLabel, type Product, type Slot, type StockResult, type Warehouse } from '../model'
import AppSelect from './AppSelect.vue'
import WeightInput from './WeightInput.vue'
import { useWeight } from '../weight'
import { showTransfers } from '../features'

const ScanCamera = defineAsyncComponent(() => import('./ScanCamera.vue'))
const props = defineProps<{
  slots: Slot[]; products: Product[]; mobile: boolean; initialMode: 'IN' | 'OUT' | 'TRANSFER'; token: string | null; warehouse: Warehouse; initialSlotId?: number | null
  appName: string; stockNeedsRefresh?: boolean; checkingStock?: boolean
}>()
const emit = defineEmits<{ saved: []; reload: []; locked: [value: boolean] }>()
const mode = ref(props.initialMode === 'TRANSFER' && !showTransfers ? 'IN' : props.initialMode)
const operationChoices = [
  { key: 'IN', label: '入库', icon: ArrowDownLeft },
  { key: 'OUT', label: '出库', icon: ArrowUpRight },
  { key: 'TRANSFER', label: '移库', icon: ArrowLeftRight },
] as const
const source = ref<number | ''>(props.initialSlotId ?? '')
const fish = computed(() => props.warehouse.type === 'FISH_MAW')
const { preference, weightText } = useWeight()
const slotLabel = computed(() => warehouseSlotLabel(props.warehouse))
const target = ref<number | ''>('')
const quantity = ref<number | ''>('')
const pieceCount = ref<number | ''>('')
const note = ref('')
const sourceSearch = ref('')
const targetSearch = ref('')
const resolved = ref<Slot>()
const initialLoading = ref(false)
const busy = ref(false)
const error = ref('')
const result = ref<StockResult>()
const pending = ref<{ path: string; body: Record<string, unknown> }>()
watch(() => busy.value || !!pending.value, value => emit('locked', value), { flush: 'sync' })
onBeforeUnmount(() => emit('locked', false))

const slots = computed(() => resolved.value ? [
  ...props.slots.filter(slot => slot.id !== resolved.value?.id), resolved.value,
].sort((a, b) => a.shelfCode.localeCompare(b.shelfCode) || a.layerNo - b.layerNo || a.cellNo - b.cellNo) : props.slots)
const from = computed(() => slots.value.find(slot => slot.id === source.value))
const to = computed(() => slots.value.find(slot => slot.id === target.value))
const isWeight = computed(() => fish.value || (from.value ? isWeightItem(from.value) : false))
const tracksPieces = computed(() => fish.value || (from.value ? from.value.headCount != null : false))
const qty = computed(() => quantity.value !== '' && Number.isFinite(Number(quantity.value)) ? Number(quantity.value) : 0)
const isTransfer = computed(() => mode.value === 'TRANSFER')
const selectableSlots = computed(() => slots.value.filter(slot => slot.productId !== null))
const sourceOptions = computed(() => selectableSlots.value.filter(s => s.id === source.value ||
  includes(sourceSearch.value, s.code, s.sku, s.productName)))
const targetOptions = computed(() => slots.value.filter(s => s.id === target.value ||
  (s.id !== source.value && includes(targetSearch.value, s.code, s.sku, s.productName))))
const maximum = computed(() => {
  if (!from.value) return 0
  if (mode.value === 'OUT') return from.value.quantity
  if (isTransfer.value) return Math.min(from.value.quantity, 2147483647 - (to.value?.quantity ?? 0))
  return 2147483647 - from.value.quantity
})
const remaining = computed(() => from.value ? decimal(from.value.quantity + qty.value * (mode.value === 'IN' ? 1 : -1)) : 0)
const remainingPieces = computed(() => (from.value?.pieceCount ?? 0) + Number(pieceCount.value || 0) * (mode.value === 'IN' ? 1 : -1))
const validation = computed(() => {
  if (!from.value) return ''
  if (qty.value > 0 && (isWeight.value ? Math.abs(qty.value * 1000 - Math.round(qty.value * 1000)) > 1e-7 : !Number.isInteger(qty.value)))
    return isWeight.value ? preference.value === 'GRAM' ? '重量最小精度为 0.5g（0.0005kg）' : '重量最小精度为 0.001 斤' : '操作数量必须为整数'
  if (!from.value.active) return '该库位已停用'
  if (from.value.productId === null) return '该库位尚未绑定商品，请在货架管理中绑定'
  if (mode.value === 'IN' && !from.value.productActive) return '商品已停用，无法入库'
  if (isTransfer.value && to.value) {
    if (to.value.id === from.value.id) return '请选择不同的来源和目标库位'
    if (!to.value.active) return '目标库位已停用'
    if (to.value.productId !== null && to.value.productId !== from.value.productId) return '目标已绑定其他商品'
    if (to.value.productId === null && !from.value.productActive) return '停用商品不能绑定到空库位'
  }
  if (tracksPieces.value) {
    if (from.value.pieceCount == null) return '个数待盘点，请先联系管理员录入实际个数'
    if (pieceCount.value !== '' && (!Number.isInteger(pieceCount.value) || pieceCount.value <= 0 || pieceCount.value > 2147483647)) return '操作个数须为1至2147483647的整数'
    if (isTransfer.value && to.value?.productId && to.value.pieceCount == null) return '目标格子个数待盘点'
    if (pieceCount.value !== '') {
      if (remainingPieces.value < 0) return '出库个数不能超过当前个数库存'
      if (remainingPieces.value > 2147483647) return '入库后个数超出允许范围'
      if (qty.value > 0 && ((remaining.value === 0) !== (remainingPieces.value === 0))) return '重量和个数须同时清零或同时有结余'
      if (isTransfer.value && to.value && (to.value.pieceCount ?? 0) + pieceCount.value > 2147483647) return '目标格子个数超出允许范围'
    }
  }
  if (maximum.value === 0) return '当前库位没有可用操作数量'
  if (qty.value > maximum.value) return '可操作数量最多为 ' + weightText(maximum.value, from.value.unit, from.value.measureType)
  return ''
})
const canSubmit = computed(() => !props.stockNeedsRefresh && from.value && qty.value > 0 && (!tracksPieces.value || (pieceCount.value !== '' && pieceCount.value > 0)) && !validation.value && (!isTransfer.value || to.value))
const total = computed(() => props.products.find(p => p.id === from.value?.productId)?.quantity)

watch(source, (next, prev) => {
  if (prev && next && prev !== next) { quantity.value = ''; pieceCount.value = ''; error.value = ''; result.value = undefined }
})

function operations(next: 'IN' | 'OUT' | 'TRANSFER') {
  if (next === 'TRANSFER' && !showTransfers) return
  if (mode.value !== next) { quantity.value = ''; pieceCount.value = '' }
  mode.value = next
  error.value = ''
  result.value = undefined
}

async function locate(destination = false) {
  error.value = ''
  try {
    const code = destination ? targetSearch.value : sourceSearch.value
    if (!code.trim()) throw new Error('请输入完整库位编号')
    const slot = await api<Slot>('/slots/by-code/' + encodeURIComponent(code.trim()))
    resolved.value = slot
    if (destination) target.value = slot.id
    else source.value = slot.id
  } catch (e) { error.value = errorMessage(e) }
}

async function scan(value: string, destination: boolean) {
  error.value = ''
  try {
    const raw = value.trim()
    const token = raw.match(/(?:^|\/m\/slot\/)([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})(?:$|[?#])/i)?.[1]
    const wechat = raw.length <= 512 && /^https?:\/\/(?:[a-zA-Z0-9-]+\.)*weixin\.qq\.com\/[!-~]+$/.test(raw)
    let slot: Slot
    if (wechat) slot = await api<Slot>('/slots/resolve/wechat', { code: raw })
    else if (token) slot = await api<Slot>('/slots/resolve/' + token.toLowerCase())
    else throw new Error('未识别到「' + props.appName + '」货架二维码')
    if (slot.warehouseId !== props.warehouse.id) throw new Error('该二维码不属于当前仓库，请扫描当前仓库的库位二维码')
    resolved.value = slot
    if (destination) target.value = slot.id
    else source.value = slot.id
  } catch (e) { error.value = errorMessage(e) }
}

watch(() => props.slots, (next, prev) => {
  const previous = resolved.value?.id === source.value ? resolved.value : prev?.find(row => row.id === source.value)
  const previousTarget = resolved.value?.id === target.value ? resolved.value : prev?.find(row => row.id === target.value)
  resolved.value = undefined
  if (pending.value || busy.value) return
  if (previous) {
    const slot = next.find(row => row.id === previous.id)
    if (!slot || slot.productId !== previous.productId || slot.unit !== previous.unit || slot.measureType !== previous.measureType) {
      source.value = target.value = quantity.value = pieceCount.value = note.value = ''
      result.value = undefined
      error.value = '原库位或绑定商品已变更，请重新选择。'
      return
    }
  }
  if (isTransfer.value && previousTarget) {
    const nextTarget = next.find(row => row.id === previousTarget.id)
    if (!nextTarget || nextTarget.productId !== previousTarget.productId || nextTarget.unit !== previousTarget.unit) {
      target.value = ''
      error.value = '目标库位或绑定商品已变更，请重新选择。'
    }
  }
})
watch(() => props.token, async token => {
  if (!token) return
  initialLoading.value = true
  await scan(token, false)
  initialLoading.value = false
}, { immediate: true })

async function submit() {
  if (busy.value || props.checkingStock || pending.value || !canSubmit.value || !from.value) return
  result.value = undefined
  error.value = ''
  const path = '/stock/' + mode.value.toLowerCase()
  const common = { requestId: requestId(), productId: from.value.productId, quantity: qty.value, ...(tracksPieces.value ? { pieceCount: Number(pieceCount.value) } : {}), note: note.value.trim() }
  const body = isTransfer.value
    ? { ...common, sourceSlotId: from.value.id, targetSlotId: to.value?.id }
    : { ...common, slotId: from.value.id }
  pending.value = { path, body }
  await send()
}

async function send() {
  if (busy.value || !pending.value) return
  const request = pending.value
  error.value = ''
  busy.value = true
  try {
    result.value = await api<StockResult>(request.path, request.body)
    pending.value = undefined
    note.value = ''
    quantity.value = ''
    pieceCount.value = ''
    emit('saved')
  } catch (e) {
    if (e instanceof ApiError && e.status >= 400 && e.status < 500) {
      pending.value = undefined
      error.value = errorMessage(e)
      emit('reload')
    } else {
      error.value = '未收到操作结果。重试会沿用原请求编号，请先确认该笔操作。'
    }
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <div class="operation-grid">
    <section class="panel form-panel">
      <div class="tabs" aria-label="库存操作类型">
        <button v-for="choice in operationChoices.filter(choice => showTransfers || choice.key !== 'TRANSFER')"
          :key="choice.key" :class="{ selected: mode === choice.key }" :disabled="busy || !!pending" @click="operations(choice.key)">
          <component :is="choice.icon" :size="18" />{{ choice.label }}
        </button>
      </div>
      <form class="form-stack" @submit.prevent="submit">
        <div v-if="result" class="success" role="status">
          <Check :size="19" /><div><strong>库存操作已入账</strong><small class="break">{{ result.documentNo }}</small>
          <span v-for="change in result.changes" :key="change.slotId" class="result-change">
            {{ slots.find(slot => slot.id === change.slotId)?.code }} {{ weightText(change.beforeQty, from?.unit, from?.measureType) }} → {{ weightText(change.afterQty, from?.unit, from?.measureType) }}<small v-if="tracksPieces">{{ pieceText(change.beforePieces) }} → {{ pieceText(change.afterPieces) }}</small>
          </span></div>
        </div>
        <fieldset :disabled="busy || initialLoading || !!pending">
          <div class="field">
            <label for="source-slot">{{ isTransfer ? '来源' + slotLabel : slotLabel }}</label>
            <ScanCamera v-if="mobile" :label="'扫描' + slotLabel + '码'" :key="'source-' + mode" @decoded="value => scan(value, false)" />
            <div class="code-entry"><input v-model="sourceSearch" :aria-label="'输入' + slotLabel + '编号'" :placeholder="'输入' + slotLabel + '编号或搜索商品'" @keydown.enter.prevent="locate()"><button type="button" class="secondary" @click="locate()">定位</button></div>
            <AppSelect id="source-slot" v-model="source" :label="isTransfer ? '来源' + slotLabel : slotLabel" required
              :options="[{ value: '', label: '请选择' + slotLabel, disabled: true }, ...sourceOptions.map(slot => ({ value: slot.id, label: slot.code,
                description: (slot.productName || '未绑定') + ' · ' + weightText(slot.quantity, slot.unit, slot.measureType) }))]" />
            <small v-if="initialLoading">正在读取二维码对应的{{ slotLabel }}…</small>
            <small v-else-if="!selectableSlots.length">暂无已绑定商品的{{ slotLabel }}，请先在货架管理中绑定商品。</small>
          </div>
          <div v-if="isTransfer" class="field">
            <label for="target-slot">目标{{ slotLabel }}</label>
            <ScanCamera v-if="mobile" :label="'扫描' + slotLabel + '码'" @decoded="value => scan(value, true)" />
            <div class="code-entry"><input v-model="targetSearch" :aria-label="'输入目标' + slotLabel + '编号'" placeholder="输入目标库位完整编号" @keydown.enter.prevent="locate(true)"><button type="button" class="secondary" @click="locate(true)">定位</button></div>
            <AppSelect id="target-slot" v-model="target" :label="'目标' + slotLabel" required
              :options="[{ value: '', label: '请选择目标' + slotLabel, disabled: true }, ...targetOptions.map(slot => ({ value: slot.id, label: slot.code,
                description: (slot.productName || '未绑定') + ' · ' + weightText(slot.quantity, slot.unit, slot.measureType) }))]" />
            <small v-if="to && to.active && to.productId === null">移库成功后将自动绑定来源商品。</small>
          </div>
          <div v-if="tracksPieces && from?.productId" class="fish-stock-info">
            <strong>{{ from.variety }} · {{ from.headCount }}头</strong>
            <span>当前 {{ weightText(from.quantity, from.unit, from.measureType) }} · {{ pieceText(from.pieceCount) }}</span>
            <small>重量和个数均按实际填写，头数仅表示规格。</small>
          </div>
          <div class="field"><label for="stock-quantity">{{ isWeight ? '操作重量' : '操作数量' + (from?.unit ? '（' + from.unit + '）' : '') }}</label>
            <WeightInput v-if="isWeight" id="stock-quantity" v-model="quantity" label="操作重量" :max="maximum" required placeholder="请输入操作重量" />
            <input v-else id="stock-quantity" v-model.number="quantity" type="number" inputmode="numeric" placeholder="请输入整数操作数量" min="1" step="1" :max="maximum" required>
          </div>
          <label v-if="tracksPieces" class="field">操作个数（个）<input v-model.number="pieceCount" type="number" inputmode="numeric" min="1" max="2147483647" step="1" required placeholder="请输入实际个数"></label>
          <label class="field">备注（选填）<textarea v-model="note" maxlength="500" rows="2" placeholder="填写操作说明"></textarea></label>
        </fieldset>
        <div v-if="mobile && from && canSubmit && !result" class="mobile-stock-preview" aria-live="polite">
          <strong>预计库存</strong>
          <span>{{ from.code }} · {{ weightText(from.quantity, from.unit, from.measureType) }} → {{ weightText(remaining, from.unit, from.measureType) }}</span>
          <span v-if="isTransfer && to">{{ to.code }} · {{ weightText(to.quantity, from.unit, from.measureType) }} → {{ weightText(decimal(to.quantity + qty), from.unit, from.measureType) }}</span>
          <span v-if="tracksPieces && canSubmit">操作后 {{ pieceText(remainingPieces) }}</span>
          <span v-if="tracksPieces && isTransfer && to">目标操作后 {{ pieceText((to.pieceCount ?? 0) + Number(pieceCount)) }}</span>
          <span v-if="isTransfer && total !== undefined">商品总库存 · {{ weightText(total, from.unit, from.measureType) }}</span>
        </div>
        <p v-if="error || validation" class="error" role="alert">{{ error || validation }}</p>
        <button v-if="pending" type="button" class="primary" :disabled="busy" @click="send">{{ busy ? '正在提交…' : '重试并确认结果' }}</button>
        <button v-else class="primary" :disabled="!canSubmit || checkingStock || busy || initialLoading">
          {{ busy ? '正在提交…' : '确认' + ({ IN: '入库', OUT: '出库', TRANSFER: '移库' }[mode]) }}
        </button>
      </form>
    </section>
    <aside v-if="!mobile" class="panel preview">
      <span class="metric-icon green"><PackageCheck :size="22" /></span>
      <h2>库存预览</h2>
      <p v-if="!from" class="muted">选择{{ slotLabel }}后查看当前库存和预计变动。</p>
      <template v-else>
        <h3>{{ from.productName || '未绑定商品' }}</h3>
        <p class="muted">{{ [from.sku, from.specification].filter(Boolean).join(' · ') }}</p>
        <dl class="detail-list">
          <div><dt>{{ from.code }} 当前库存</dt><dd>{{ weightText(from.quantity, from.unit, from.measureType) }}<small v-if="tracksPieces">{{ pieceText(from.pieceCount) }}</small></dd></div>
          <div v-if="canSubmit"><dt>{{ from.code }} 预计库存</dt><dd>{{ weightText(remaining, from.unit, from.measureType) }}</dd></div>
          <div v-if="isTransfer && to"><dt>{{ to.code }} 当前库存</dt><dd>{{ weightText(to.quantity, from.unit, from.measureType) }}</dd></div>
          <div v-if="isTransfer && to && canSubmit"><dt>{{ to.code }} 预计库存</dt><dd>{{ weightText(decimal(to.quantity + qty), from.unit, from.measureType) }}</dd></div>
          <div v-if="tracksPieces && canSubmit"><dt>操作后个数</dt><dd>{{ pieceText(remainingPieces) }}</dd></div>
          <div v-if="total !== undefined"><dt>商品总库存</dt><dd>{{ weightText(total, from.unit, from.measureType) }}</dd></div>
        </dl>
      </template>
    </aside>
  </div>
</template>
