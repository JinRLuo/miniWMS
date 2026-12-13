<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { Boxes, ChevronDown, ChevronUp, Grid2X2, Info, List, Plus, Printer, QrCode, Search, X } from 'lucide-vue-next'
import { api, ApiError, errorMessage } from '../api'
import FishShelfBoard from './FishShelfBoard.vue'
import LabelPrinter from './LabelPrinter.vue'
import AppSelect from './AppSelect.vue'
import WeightInput from './WeightInput.vue'
import { useWeight } from '../weight'
import {
  commonCountUnits, convertedWeight, includes, isWeightItem, pieceText, requestId, storageSlotLabel, storageTypeLabel,
  storageTypeOptions, warehouseDashboardUnit, warehouseSlotLabel, warehouseStorageType,
  type Account, type MeasureType, type Product, type Shelf, type Slot, type StorageType, type Warehouse,
} from '../model'

const props = defineProps<{
  page: string; lowStockRequest?: number; products: Product[]; shelves: Shelf[]; slots: Slot[]; user: Account; mobile: boolean; warehouse: Warehouse
}>()
const emit = defineEmits<{ changed: []; history: [slot: string]; stock: [slotId: number, mode: 'IN' | 'OUT']; locked: [value: boolean] }>()
const fish = computed(() => props.warehouse.type === 'FISH_MAW')
const dashboardIsWeight = computed(() => warehouseDashboardUnit(props.warehouse) === 'WEIGHT')
const { weightText, unitPriceLabel, unitPriceText } = useWeight()
const defaultStorage = computed(() => warehouseStorageType(props.warehouse))
const slotLabel = computed(() => warehouseSlotLabel(props.warehouse))
const defaultCellsPerLayer = 2
const layerCells = ref<number[]>([])
const cellsPerLayer = ref(defaultCellsPerLayer)
const floorSlotCount = ref(6)
const search = ref('')
const shelfFilter = ref<number | ''>('')
const slotState = ref('ALL')
const lowOnly = ref(false)
const visual = ref(true)
const inventoryMode = ref<'product' | 'slot'>(fish.value ? 'slot' : 'product')
const expanded = ref<number | null>(null)
const busy = ref(false)
const error = ref('')
const actionSlot = ref<Slot>()
const actionProduct = ref<Product>()
const actionShelf = ref<Shelf>()
const shelfSlots = computed(() => props.slots.filter(slot => slot.shelfId === actionShelf.value?.id))
const blockingSlots = computed(() => shelfSlots.value.filter(slot =>
  slot.productId != null || slot.quantity !== 0 || (slot.pieceCount ?? 0) !== 0))
const unbindPieces = ref<number | ''>('')
const actionNote = ref('')
const pendingUnbind = ref<{ path: string; body: Record<string, unknown> }>()
watch(() => busy.value || !!pendingUnbind.value, value => emit('locked', value), { flush: 'sync' })
onBeforeUnmount(() => emit('locked', false))
const editor = ref<'product' | 'product-delete' | 'shelf' | 'shelf-delete' | 'slot' | 'count' | 'unbind' | 'delete' | 'qr' | null>(null)
const dialog = ref<HTMLDialogElement>()
const editId = ref<number | null>(null)
const editCode = ref('')
const qrSlots = ref<Slot[]>([])
const productForm = ref({
  sku: '', name: '', barcode: '', category: '', specification: '', unit: '件',
  measureType: 'COUNT' as MeasureType, unitWeight: null as number | null | '', imageUrl: '', warningLevel: null as number | null | '',
  active: true, note: '', variety: '', headCount: null as number | null, unitPrice: null as number | null | '',
})
const shelfForm = ref({
  code: '', name: '', layerCount: 4, storageType: 'SHELF_LAYER' as StorageType,
})
const countForm = ref({ productId: null as number | null, pieceCount: '' as number | '', expectedQuantity: 0, expectedPieceCount: null as number | null, note: '' })
const slotForm = ref({ productId: null as number | null, active: true })
const editedProduct = computed(() => props.products.find(product => product.id === editId.value))
const hasProductHistory = computed(() => !!editedProduct.value?.specificationLocked)
const productIsWeight = computed(() => fish.value || productForm.value.measureType === 'WEIGHT')
const shelfNeedsCellGrid = computed(() => shelfForm.value.storageType === 'GRID_RACK' || shelfForm.value.storageType === 'PALLET')
const shelfCellWord = computed(() => shelfForm.value.storageType === 'PALLET' ? '托盘位' : '格')

function productDeletionReason(product: Product) {
  if (product.quantity !== 0 || (product.pieceCount != null && product.pieceCount !== 0)) return '请先清空全部库存，再解绑货架后删除'
  if (props.slots.some(slot => slot.productId === product.id)) return '请先解绑全部货架后删除'
  return ''
}

watch(() => shelfForm.value.layerCount, layers => {
  layerCells.value = Array.from({ length: Math.max(0, Math.min(100, Number(layers) || 0)) }, (_, i) => layerCells.value[i] ?? cellsPerLayer.value)
})

watch(() => shelfForm.value.storageType, next => {
  if (editId.value) return
  if (next === 'FLOOR_STACK') {
    shelfForm.value.layerCount = 1
  } else if (next === 'PALLET') {
    shelfForm.value.layerCount = 1
    cellsPerLayer.value = 4
    layerCells.value = [4]
  } else if (next === 'GRID_RACK') {
    shelfForm.value.layerCount = 3
    cellsPerLayer.value = 2
    layerCells.value = [2, 2, 2]
  } else {
    shelfForm.value.layerCount = 4
  }
})

function setMeasureType(next: MeasureType) {
  if (hasProductHistory.value || (next === 'WEIGHT' && !dashboardIsWeight.value)) return
  productForm.value.measureType = next
  if (next === 'WEIGHT') {
    productForm.value.unit = '斤'
    productForm.value.unitWeight = 1
  } else {
    if (!productForm.value.unit || ['斤', 'g', 'kg', '克', '千克', '公斤'].includes(productForm.value.unit.toLowerCase())) {
      productForm.value.unit = '瓶'
    }
    if (productForm.value.unitWeight === 1 && !editId.value) productForm.value.unitWeight = null
    if (typeof productForm.value.warningLevel === 'number' && !Number.isInteger(productForm.value.warningLevel)) {
      productForm.value.warningLevel = Math.round(productForm.value.warningLevel)
    }
  }
}

const admin = computed(() => props.user.role === 'ADMIN' && !props.mobile)
const isLow = (product: Product) => product.active && product.warningLevel !== null && product.quantity < product.warningLevel
const specView = computed(() => fish.value && (props.page === 'products' || inventoryMode.value === 'product'))
const variety = ref('')
const varieties = computed(() => [...new Set(props.products.map(p => p.variety).filter((v): v is string => !!v))]
  .sort((a, b) => a.localeCompare(b, 'zh-CN')))
watch(varieties, names => { if (!names.includes(variety.value)) variety.value = '' })
const sortColumns = { name: '规格名', headCount: '头数', quantity: '重量' } as const
type SortField = keyof typeof sortColumns
const sortField = ref<SortField>('name')
const descending = ref(false)
function sortBy(field: SortField) {
  descending.value = field === sortField.value ? !descending.value : field === 'quantity'
  sortField.value = field
}
watch(() => props.lowStockRequest, request => {
  if (!request) return
  inventoryMode.value = 'product'
  lowOnly.value = true
  search.value = variety.value = ''
  expanded.value = null
}, { immediate: true })
const filteredProducts = computed(() => {
  const rows = props.products.filter(p => (!lowOnly.value || isLow(p)) &&
    (!specView.value || !variety.value || p.variety === variety.value) &&
    includes(search.value, p.sku, p.name, p.barcode, p.category, p.specification, p.variety, String(p.headCount ?? '')))
  if (!specView.value) return rows
  const direction = descending.value ? -1 : 1
  return rows.sort((a, b) => {
    const headValue = (value: number | null) => value ?? Number.POSITIVE_INFINITY
    const heads = a.headCount === b.headCount ? 0 : headValue(a.headCount) - headValue(b.headCount)
    const name = (a.variety || a.name).localeCompare(b.variety || b.name, 'zh-CN') || heads
    const primary = sortField.value === 'quantity' ? a.quantity - b.quantity : sortField.value === 'headCount' ? heads : name
    return direction * primary || name || a.id - b.id
  })
})
const shelfNames = computed(() => new Map(props.shelves.map(shelf => [shelf.id, shelf.name])))
const filteredSlots = computed(() => props.slots.filter(s =>
  (!shelfFilter.value || s.shelfId === shelfFilter.value) && includes(search.value, s.code, s.sku, s.productName, s.variety, String(s.headCount ?? ''), shelfNames.value.get(s.shelfId) ?? '') &&
  (slotState.value === 'ALL' ||
    (slotState.value === 'STOCKED' && s.quantity > 0) ||
    (slotState.value === 'BOUND' && s.productId !== null && s.quantity === 0) ||
    (slotState.value === 'EMPTY' && s.productId === null))))
const visibleShelves = computed(() => props.shelves.filter(s => !shelfFilter.value || s.id === shelfFilter.value))
watch(() => props.shelves, shelves => {
  if (shelfFilter.value && !shelves.some(s => s.id === shelfFilter.value)) shelfFilter.value = ''
})
watch(() => props.page, () => { search.value = variety.value = ''; shelfFilter.value = ''; lowOnly.value = false; slotState.value = 'ALL'; expanded.value = null })

async function open(kind: typeof editor.value) {
  error.value = ''
  editor.value = kind
  await nextTick()
  if (dialog.value && !dialog.value.open) dialog.value.showModal()
}
function close() { if (!busy.value && !pendingUnbind.value) dialog.value?.close() }
function editProduct(p?: Product) {
  editId.value = p?.id ?? null
  const measureType: MeasureType = fish.value ? 'WEIGHT' : p ? (isWeightItem(p) ? 'WEIGHT' : 'COUNT') : 'COUNT'
  productForm.value = {
    sku: p?.sku ?? '', name: p?.name ?? '', barcode: p?.barcode ?? '', category: p?.category ?? '',
    specification: p?.specification ?? '', unit: p?.unit ?? (measureType === 'WEIGHT' ? '斤' : '件'),
    measureType, unitWeight: p?.unitWeight ?? null, imageUrl: p?.imageUrl ?? '',
    warningLevel: p?.warningLevel ?? null, active: p?.active ?? true, note: p?.note ?? '',
    variety: p?.variety ?? '', headCount: p?.headCount ?? null, unitPrice: p?.unitPrice ?? null,
  }
  void open('product')
}
function deleteProduct(product: Product) {
  if (productDeletionReason(product)) return
  actionProduct.value = { ...product }
  void open('product-delete')
}
function confirmProductDeletion() {
  if (editor.value === 'product-delete' && actionProduct.value) return submitDeletion('/products/' + actionProduct.value.id)
}
function deleteShelf(shelf: Shelf) {
  actionShelf.value = shelf
  void open('shelf-delete')
}
function inspectShelf() {
  if (!actionShelf.value) return
  shelfFilter.value = actionShelf.value.id
  slotState.value = 'ALL'
  search.value = ''
  visual.value = false
  close()
}
function confirmShelfDeletion() {
  if (editor.value !== 'shelf-delete' || !actionShelf.value || blockingSlots.value.length) return
  return submitDeletion('/shelves/' + actionShelf.value.id)
}
async function submitDeletion(path: string) {
  if (!admin.value || busy.value) return
  busy.value = true
  error.value = ''
  try {
    await api(path, undefined, 'DELETE')
    dialog.value?.close()
    emit('changed')
  } catch (e) {
    error.value = errorMessage(e)
    if (e instanceof ApiError && [404, 409].includes(e.status)) emit('changed')
  } finally { busy.value = false }
}
function editShelf(s?: Shelf) {
  editId.value = s?.id ?? null
  const type: StorageType = s?.storageType ?? defaultStorage.value
  const layers = s?.layerCount ?? (type === 'FLOOR_STACK' || type === 'PALLET' ? 1 : type === 'GRID_RACK' ? 3 : 4)
  if (!s) cellsPerLayer.value = type === 'PALLET' ? 4 : defaultCellsPerLayer
  shelfForm.value = { code: s?.code ?? '', name: s?.name ?? '', layerCount: layers, storageType: type }
  if (type === 'FLOOR_STACK') {
    floorSlotCount.value = s ? props.slots.filter(slot => slot.shelfId === s.id).length : 6
    layerCells.value = [floorSlotCount.value]
  } else {
    layerCells.value = Array.from({ length: layers }, (_, i) => s
      ? props.slots.filter(slot => slot.shelfId === s.id && slot.layerNo === i + 1).length
      : (type === 'PALLET' ? 4 : cellsPerLayer.value))
  }
  void open('shelf')
}
function editSlot(s: Slot) {
  editId.value = s.id
  editCode.value = s.code
  slotForm.value = { productId: s.productId, active: true }
  void open('slot')
}
function countSlot(slot: Slot) {
  editId.value = slot.id
  editCode.value = slot.code
  countForm.value = { productId: slot.productId, pieceCount: slot.pieceCount ?? '', expectedQuantity: slot.quantity, expectedPieceCount: slot.pieceCount, note: '' }
  void open('count')
}
function slotAction(slot: Slot, kind: 'unbind' | 'delete') {
  actionSlot.value = { ...slot }
  actionNote.value = ''
  unbindPieces.value = ''
  editId.value = slot.id
  editCode.value = slot.code
  void open(kind)
}
async function confirmSlotAction() {
  if (busy.value || !actionSlot.value) return
  const slot = actionSlot.value
  const tracksPieces = fish.value || slot.headCount != null
  if (editor.value === 'unbind' && !pendingUnbind.value) {
    if (tracksPieces && slot.pieceCount == null && slot.quantity > 0 && (!Number.isInteger(unbindPieces.value) || Number(unbindPieces.value) <= 0)) {
      error.value = '请填写格子中实际剩余个数'; return
    }
    pendingUnbind.value = { path: '/slots/' + slot.id + '/unbind', body: {
      requestId: requestId(), productId: slot.productId, expectedQuantity: slot.quantity,
      expectedPieceCount: tracksPieces ? slot.pieceCount : null,
      ...(tracksPieces && slot.pieceCount == null && slot.quantity > 0 ? { pieceCount: Number(unbindPieces.value) } : {}),
      note: actionNote.value.trim(),
    } }
  }
  busy.value = true
  error.value = ''
  try {
    if (editor.value === 'unbind' && pendingUnbind.value) await api(pendingUnbind.value.path, pendingUnbind.value.body)
    else await api('/slots/' + slot.id, undefined, 'DELETE')
    pendingUnbind.value = undefined
    dialog.value?.close()
    emit('changed')
  } catch (e) {
    if (editor.value === 'unbind' && (!(e instanceof ApiError) || e.status === 0 || e.status >= 500 || [408, 429].includes(e.status))) {
      error.value = '解绑结果尚未确认，请重试原请求，避免重复出库。'
    } else {
      pendingUnbind.value = undefined
      error.value = errorMessage(e)
      if (e instanceof ApiError && [404, 409].includes(e.status)) emit('changed')
    }
  } finally { busy.value = false }
}
function printLabels(slots: Slot[]) {
  qrSlots.value = slots
  void open('qr')
}
async function save() {
  if (busy.value || !editor.value || ['qr', 'unbind', 'delete', 'product-delete', 'shelf-delete'].includes(editor.value)) return
  busy.value = true
  error.value = ''
  const path = editor.value === 'product' ? '/products' : editor.value === 'shelf' ? '/shelves' : '/slots'
  const measureType: MeasureType = productIsWeight.value ? 'WEIGHT' : 'COUNT'
  const body = editor.value === 'product' ? {
    ...productForm.value,
    warehouseId: props.warehouse.id,
    measureType,
    unit: measureType === 'WEIGHT' ? '斤' : productForm.value.unit,
    unitWeight: measureType === 'WEIGHT' ? 1 : (productForm.value.unitWeight === '' ? null : productForm.value.unitWeight),
    sku: productForm.value.sku || (fish.value ? 'YJ-' : 'SKU-') + requestId().slice(0, 12).toUpperCase(),
    name: fish.value ? productForm.value.variety + ' · ' + productForm.value.headCount + '头' : productForm.value.name,
    unitPrice: productForm.value.unitPrice !== '' && productForm.value.unitPrice !== null ? productForm.value.unitPrice : null,
    warningLevel: productForm.value.warningLevel === '' ? null : productForm.value.warningLevel,
  }
    : editor.value === 'shelf' ? {
      code: shelfForm.value.code,
      name: shelfForm.value.name,
      layerCount: shelfForm.value.storageType === 'FLOOR_STACK' ? 1 : shelfForm.value.layerCount,
      warehouseId: props.warehouse.id,
      storageType: shelfForm.value.storageType,
      cellCounts: shelfForm.value.storageType === 'FLOOR_STACK'
        ? [floorSlotCount.value]
        : shelfNeedsCellGrid.value ? layerCells.value : undefined,
    }
    : editor.value === 'count' ? countForm.value : { productId: slotForm.value.productId, active: true }
  try {
    await api(path + (editId.value ? '/' + editId.value : '') + (editor.value === 'count' ? '/piece-count' : ''), body, editId.value ? 'PUT' : 'POST')
    dialog.value?.close()
    emit('changed')
  } catch (e) {
    error.value = errorMessage(e)
    if ((editor.value === 'product' || editor.value === 'count') && e instanceof ApiError && e.status === 409) emit('changed')
  }
  finally { busy.value = false }
}
</script>

<template>
  <section :class="['panel', { 'shelf-management': page === 'shelves' }]">
    <div class="toolbar">
      <label class="searchbox"><Search :size="17" /><input v-model="search" :placeholder="specView ? '搜索规格名、头数或 SKU' : fish ? '搜索货架、格子编号、品种或头数' : page === 'products' || (page === 'inventory' && inventoryMode === 'product') ? '搜索商品名、SKU、规格或条码' : '搜索货架/区域、库位编号、商品或 SKU'" aria-label="搜索"></label>
      <AppSelect v-if="page === 'shelves' || (page === 'inventory' && inventoryMode === 'slot')" v-model="shelfFilter" label="按货架筛选"
        :options="[{ value: '', label: '全部货架 / 区域' }, ...shelves.map(s => ({ value: s.id, label: s.code + ' · ' + s.name }))]" />
      <AppSelect v-if="specView" v-model="variety" label="按品种筛选"
        :options="[{ value: '', label: '全部品种' }, ...varieties.map(name => ({ value: name, label: name }))]" />
      <AppSelect v-if="page === 'shelves' || (page === 'inventory' && inventoryMode === 'slot')" v-model="slotState" :label="'按' + slotLabel + '状态筛选'"
        :options="[{ value: 'ALL', label: '全部状态' }, { value: 'STOCKED', label: '有库存' }, { value: 'BOUND', label: '待入库' }, { value: 'EMPTY', label: '未绑定' }]" />
      <label v-if="page === 'inventory' && inventoryMode === 'product'" class="check"><input v-model="lowOnly" type="checkbox"> 仅低库存</label>
      <div class="toolbar-end">
        <div v-if="page === 'inventory'" class="tabs compact">
          <button :class="{ selected: inventoryMode === 'product' }" @click="inventoryMode = 'product'">{{ fish ? '按规格' : '按商品' }}</button>
          <button :class="{ selected: inventoryMode === 'slot' }" @click="inventoryMode = 'slot'">按{{ slotLabel }}</button>
        </div>
        <button v-if="page === 'products' && admin" class="primary" @click="editProduct()"><Plus :size="17" /> {{ fish ? '新增鱼胶规格' : '新增商品' }}</button>
        <template v-if="page === 'shelves'">
          <button class="secondary" @click="visual = !visual"><component :is="visual ? List : Grid2X2" :size="16" />{{ visual ? '列表' : '库位图' }}</button>
          <button v-if="admin" class="secondary" :disabled="!filteredSlots.length" @click="printLabels(filteredSlots)"><Printer :size="16" />打印标签</button>
          <button v-if="admin" class="primary" @click="editShelf()"><Plus :size="17" /> 新增货架 / 区域</button>
        </template>
      </div>
    </div>
    <div v-if="page === 'products' || (page === 'inventory' && inventoryMode === 'product')" class="table-scroll">
      <div v-if="mobile && specView" class="mobile-spec-sort">
        <button v-for="(label, field) in sortColumns" :key="field" class="sort-button" :aria-pressed="sortField === field" @click="sortBy(field)">
          {{ label }}<component v-if="sortField === field" :is="descending ? ChevronDown : ChevronUp" :size="15" />
        </button>
      </div>
      <table v-if="filteredProducts.length" role="table">
        <thead role="rowgroup"><tr role="row">
          <template v-if="specView">
            <th v-for="(label, field) in sortColumns" :key="field" scope="col" class="sortable"
              :aria-sort="sortField !== field ? 'none' : descending ? 'descending' : 'ascending'">
              <button class="sort-button" :tabindex="mobile ? -1 : 0" @click="sortBy(field)"
                :title="label + (sortField === field ? (descending ? '当前降序，点击升序' : '当前升序，点击降序') : '排序')">
                {{ label }}<span class="sort-arrows" aria-hidden="true"><ChevronUp /><ChevronDown /></span>
              </button>
            </th>
          </template>
          <template v-else><th scope="col">商品</th><th scope="col">条码</th><th scope="col">分类 / 规格</th><th scope="col">总库存</th></template>
          <th scope="col">单价</th><th scope="col">预警值</th><th scope="col">状态</th><th scope="col">操作</th>
        </tr></thead>
        <tbody role="rowgroup">
          <template v-for="p in filteredProducts" :key="p.id">
            <tr role="row">
              <td role="cell"><div class="object-cell"><img v-if="p.imageUrl" :src="p.imageUrl" alt="" loading="lazy" referrerpolicy="no-referrer">
                <span v-else class="product-icon"><Boxes :size="17" /></span><div>{{ fish ? p.variety || p.name : p.name }}<small class="code">{{ p.sku }}</small></div></div></td>
              <td v-if="!fish" role="cell" data-label="条码">{{ p.barcode || '—' }}</td>
              <td role="cell" :data-label="fish ? '头数' : '分类 / 规格'">{{ fish ? (p.headCount == null ? '—' : p.headCount + '头') : [p.category, p.specification].filter(Boolean).join(' / ') || '—' }}</td>
              <td role="cell" :data-label="fish ? '重量' : '总库存'"><strong>{{ weightText(p.quantity, p.unit, p.measureType) }}</strong><small v-if="fish">{{ pieceText(p.pieceCount) }}</small><small v-else-if="convertedWeight(p.quantity, p) != null">合 {{ weightText(convertedWeight(p.quantity, p)!, '斤', 'WEIGHT') }} · {{ weightText(p.unitWeight!, '斤', 'WEIGHT') }}/{{ p.unit }}</small><small v-else>{{ isWeightItem(p) ? '按重量' : '按数量' }}</small></td>
              <td role="cell" data-label="单价">{{ unitPriceText(p.unitPrice, p.unit, p.measureType) }}</td>
              <td role="cell" data-label="预警值">{{ p.warningLevel === null ? '—' : weightText(p.warningLevel, p.unit, p.measureType) }}</td>
              <td role="cell" data-label="状态"><span :class="['badge', !p.active ? 'neutral' : isLow(p) ? 'out' : 'in']">{{ !p.active ? '已停用' : isLow(p) ? '低库存' : '启用' }}</span></td>
              <td role="cell"><div class="row-actions"><button class="text-button" :aria-expanded="expanded === p.id" @click="expanded = expanded === p.id ? null : p.id">库位分布</button>
                <button v-if="page === 'products' && admin" class="text-button" @click="editProduct(p)">编辑</button>
                <button v-if="page === 'products' && admin" class="text-button" :disabled="!!productDeletionReason(p)" :title="productDeletionReason(p) || '删除后保留历史出入库记录'" @click="deleteProduct(p)">删除</button></div></td>
            </tr>
            <tr v-if="expanded === p.id" class="distribution" role="row"><td :colspan="fish ? 7 : 8" role="cell">
              <strong>{{ slotLabel }}分布</strong>
              <div v-for="slot in slots.filter(s => s.productId === p.id)" :key="slot.id"><span class="code">{{ slot.code }}</span> {{ weightText(slot.quantity, p.unit, p.measureType) }}<span v-if="fish"> · {{ pieceText(slot.pieceCount) }}</span><button v-if="fish && admin" class="text-button" @click="countSlot(slot)">盘点个数</button></div>
              <span v-if="!slots.some(s => s.productId === p.id)" class="muted">暂无绑定{{ slotLabel }}。</span>
            </td></tr>
          </template>
        </tbody>
      </table>
      <p v-else class="empty">没有符合条件的商品。</p>
    </div>
    <FishShelfBoard v-else-if="page === 'shelves' && visual" :shelves="visibleShelves" :slots="slots"
      :matching-slots="filteredSlots" :filtering="!!search.trim() || slotState !== 'ALL'" :admin="admin" :warehouse="warehouse"
      @edit-shelf="editShelf" @delete-shelf="deleteShelf" @edit-slot="editSlot" @count="countSlot" @unbind="slot => slotAction(slot, 'unbind')" @delete="slot => slotAction(slot, 'delete')" @print="printLabels" @history="code => $emit('history', code)" @stock="(id, mode) => $emit('stock', id, mode)" />
    <div v-else class="table-scroll">
      <div v-if="page === 'shelves' && visibleShelves.length" class="shelf-strip">
        <div v-for="s in visibleShelves" :key="s.id">
          <strong>{{ s.code }}</strong>
          <span>{{ s.name }} · {{ storageTypeLabel[s.storageType ?? defaultStorage] }} · {{ slots.filter(slot => slot.shelfId === s.id).length }} 位</span>
          <button v-if="admin" class="text-button" @click="editShelf(s)">编辑</button>
          <button v-if="admin" class="text-button shelf-delete" :aria-label="'删除' + s.name" @click="deleteShelf(s)">删除</button>
        </div>
      </div>
      <table v-if="filteredSlots.length" role="table">
        <thead role="rowgroup"><tr role="row"><th scope="col">{{ slotLabel }}</th><th scope="col">类型</th><th scope="col">商品</th><th scope="col">单价</th><th scope="col">当前库存</th><th scope="col">状态</th><th scope="col">操作</th></tr></thead>
        <tbody role="rowgroup"><tr v-for="slot in filteredSlots" :key="slot.id" role="row">
          <td role="cell" class="code">{{ slot.code }}</td>
          <td role="cell" data-label="类型">{{ storageTypeLabel[slot.storageType ?? defaultStorage] }}</td>
          <td role="cell" data-label="商品">{{ slot.productName ?? '—' }}<small v-if="slot.sku">{{ slot.sku }}</small></td>
          <td role="cell" data-label="单价">{{ slot.productId ? unitPriceText(slot.unitPrice, slot.unit, slot.measureType) : '—' }}</td>
          <td role="cell" data-label="当前库存"><strong>{{ slot.productId ? weightText(slot.quantity, slot.unit, slot.measureType) : '0' }}</strong><small v-if="slot.headCount != null">{{ pieceText(slot.pieceCount) }}</small><small v-else-if="slot.productId && convertedWeight(slot.quantity, slot) != null">合 {{ weightText(convertedWeight(slot.quantity, slot)!, '斤', 'WEIGHT') }}</small></td>
          <td role="cell" data-label="状态"><span :class="['badge', slot.productId !== null ? 'in' : 'neutral']">{{ slot.productId === null ? '空闲' : '已绑定' }}</span></td>
          <td role="cell"><div class="row-actions">
            <button class="text-button" @click="$emit('history', slot.code)">流水</button>
            <button v-if="admin && slot.productId && slot.headCount != null" class="text-button" @click="countSlot(slot)">盘点个数</button>
            <button v-if="admin && slot.productId" class="text-button" @click="slotAction(slot, 'unbind')">解绑商品</button>
            <button v-if="admin && !slot.productId && slot.quantity === 0" class="text-button" @click="slotAction(slot, 'delete')">删除空位</button>
            <button v-if="page === 'shelves' && admin && !slot.productId" class="text-button" @click="editSlot(slot)">绑定商品</button>
            <button v-if="page === 'shelves' && !mobile" class="text-button" @click="printLabels([slot])"><QrCode :size="16" /> 二维码</button>
          </div></td>
        </tr></tbody>
      </table>
      <p v-else class="empty">没有符合条件的{{ slotLabel }}。</p>
    </div>
  </section>

  <dialog ref="dialog" :class="{ 'qr-dialog': editor === 'qr' }" @close="editor = null" @cancel="event => { if (busy || pendingUnbind) event.preventDefault() }">
    <div class="dialog-head">
      <h2 v-if="editor === 'shelf-delete'">删除货架 / 区域</h2>
      <h2 v-else>{{ editor === 'product' ? (editId ? (fish ? '编辑鱼胶规格' : '编辑商品') : (fish ? '新增鱼胶规格' : '新增商品')) : editor === 'product-delete' ? (fish ? '删除鱼胶规格' : '删除商品') : editor === 'shelf' ? (editId ? '编辑货架 / 区域' : '新增货架 / 区域') : editor === 'unbind' ? '解绑商品 · ' + editCode : editor === 'delete' ? '删除空位 · ' + editCode : editor === 'count' ? '盘点个数 · ' + editCode : editor === 'slot' ? '绑定商品 · ' + editCode : '库位二维码标签' }}</h2>
      <button class="icon-button" aria-label="关闭" :disabled="busy || !!pendingUnbind" @click="close"><X :size="20" /></button>
    </div>
    <LabelPrinter v-if="editor === 'qr'" :slots="qrSlots" @close="close" />
    <form v-else-if="editor === 'shelf-delete'" class="form-stack dialog-form" @submit.prevent="confirmShelfDeletion">
      <strong class="break">{{ actionShelf?.code }} · {{ actionShelf?.name }}</strong>
      <template v-if="blockingSlots.length">
        <p class="error" role="alert">暂时无法删除。还有 {{ blockingSlots.length }} 个库位已绑定商品或有库存。</p>
        <p class="code break">{{ blockingSlots.slice(0, 6).map(slot => slot.code).join('、') }}{{ blockingSlots.length > 6 ? ' 等' : '' }}</p>
        <p class="muted">请先核对库存并解绑商品。解绑会将该库位的剩余库存全部出库。</p>
      </template>
      <template v-else>
        <p>确认删除整个货架或区域及其全部 <strong>{{ shelfSlots.length }}</strong> 个库位？原二维码将失效，编号无法重复使用。</p>
        <p class="muted">历史出入库和移库记录会保留。删除后无法恢复。</p>
      </template>
      <p v-if="error && !blockingSlots.length" class="error" role="alert">{{ error }}</p>
      <div class="dialog-foot">
        <button type="button" class="secondary" :disabled="busy" @click="close">取消</button>
        <button v-if="blockingSlots.length" type="button" class="primary" :disabled="busy" @click="inspectShelf">查看库位</button>
        <button v-else class="primary shelf-delete" :disabled="busy">{{ busy ? '删除中…' : '确认删除' }}</button>
      </div>
    </form>
    <form v-else-if="editor === 'product-delete'" class="form-stack dialog-form" @submit.prevent="confirmProductDeletion">
      <p>确认删除 <strong>{{ actionProduct?.name }}</strong>？仅可删除库存为空且已解绑全部库位的{{ fish ? '鱼胶规格' : '商品' }}。</p>
      <p class="muted">删除后不再显示在商品列表和库存查询中，之前的出入库记录、移库记录和报表仍会保留。</p>
      <p v-if="error" class="error" role="alert">{{ error }}</p>
      <div class="dialog-foot"><button type="button" class="secondary" :disabled="busy" @click="close">取消</button><button class="primary" :disabled="busy">{{ busy ? '删除中…' : '确认删除' }}</button></div>
    </form>
    <form v-else-if="editor === 'unbind' || editor === 'delete'" class="form-stack dialog-form" @submit.prevent="confirmSlotAction">
      <template v-if="actionSlot">
        <p v-if="editor === 'unbind'">解绑 <strong>{{ actionSlot.productName }}</strong> 后，将自动出库该库位全部 <strong>{{ weightText(actionSlot.quantity, actionSlot.unit, actionSlot.measureType) }}<template v-if="fish || actionSlot.headCount != null"> · {{ pieceText(actionSlot.pieceCount) }}</template></strong>，保留出库流水，库位恢复为空位。</p>
        <p v-else>删除空位 <strong>{{ actionSlot.code }}</strong> 后，库位从货架/区域中移除，原二维码失效。已有历史流水仍可查询，其他库位编号保持不变。</p>
        <fieldset :disabled="busy || !!pendingUnbind">
          <label v-if="editor === 'unbind' && (fish || actionSlot.headCount != null) && actionSlot.pieceCount == null && actionSlot.quantity > 0" class="field">实际剩余个数（个）<input v-model.number="unbindPieces" type="number" min="1" max="2147483647" step="1" required placeholder="原库存未记录个数，请实际清点后填写"></label>
          <label v-if="editor === 'unbind'" class="field">解绑说明（选填）<textarea v-model.trim="actionNote" rows="2" maxlength="450"></textarea></label>
        </fieldset>
      </template>
      <p v-if="error" class="error" role="alert">{{ error }}</p>
      <div class="dialog-foot"><button type="button" class="secondary" :disabled="busy || !!pendingUnbind" @click="close">取消</button><button class="primary" :disabled="busy">{{ busy ? '处理中…' : pendingUnbind ? '重试并确认解绑结果' : editor === 'unbind' ? '确认全部出库并解绑' : '确认删除空位' }}</button></div>
    </form>
    <form v-else class="form-stack dialog-form" @submit.prevent="save">
      <fieldset :disabled="busy">
        <template v-if="editor === 'product'">
          <div v-if="hasProductHistory" id="specification-edit-notice" class="specification-lock-notice" role="note">
            <Info :size="18" aria-hidden="true" />
            <div v-if="fish"><strong>品种、头数和单价均可修改</strong><p>修改品种或头数会同步更新商品名称及历史记录的规格显示和筛选，不改变库存重量、实际个数及出入库数量。</p></div>
            <div v-else>
              <strong>计量方式已锁定</strong>
              <p>该商品已有库存流水。<template v-if="!productIsWeight">修改计量单位后，库存和历史流水会显示新单位，数量保持原值。</template></p>
            </div>
          </div>
          <div v-if="!fish" class="field">
            <span>计量方式</span>
            <div class="measure-toggle">
              <button type="button" :class="{ selected: productForm.measureType === 'COUNT' }" :disabled="hasProductHistory" @click="setMeasureType('COUNT')">按数量</button>
              <button type="button" :class="{ selected: productForm.measureType === 'WEIGHT' }" :disabled="hasProductHistory || !dashboardIsWeight" :title="!dashboardIsWeight ? '当前仓库按件数汇总，如需称重请在仓库管理改为按重量汇总' : undefined" @click="setMeasureType('WEIGHT')">按重量</button>
            </div>
            <small v-if="!dashboardIsWeight">当前仓库工作台按「件数」汇总，仅支持按数量商品；如需称重管理请先在「仓库管理」将工作台单位改为「重量」。</small>
          </div>
          <div class="form-columns">
            <label class="field">{{ fish ? '规格编号（留空自动生成）' : 'SKU 编号（留空自动生成）' }}<input v-model.trim="productForm.sku" maxlength="64"></label>
            <label v-if="!fish" class="field">商品名称<input v-model.trim="productForm.name" required maxlength="160"></label>
            <label v-if="!fish" class="field">商品条码<input v-model.trim="productForm.barcode" maxlength="80"></label>
            <label v-if="!fish" class="field">分类<input v-model.trim="productForm.category" maxlength="80"></label>
            <label v-if="!fish" class="field">规格描述（选填）<input v-model.trim="productForm.specification" maxlength="100" placeholder="如 500g/盒、一级大枣"></label>
            <div v-if="!fish && !productIsWeight" class="field">
              <label for="product-unit">计量单位</label>
              <input id="product-unit" v-model.trim="productForm.unit" :aria-describedby="hasProductHistory ? 'specification-edit-notice' : undefined" required maxlength="16" placeholder="如 瓶、盒、箱">
              <div class="unit-chips">
                <button v-for="u in commonCountUnits" :key="u" type="button" :class="['unit-chip', { selected: productForm.unit === u }]" @click="productForm.unit = u">{{ u }}</button>
              </div>
            </div>
            <div v-if="!fish && !productIsWeight" class="field">
              <label for="unit-weight">单件重量（每{{ productForm.unit || '件' }}{{ dashboardIsWeight ? '，必填' : '，选填' }}）</label>
              <WeightInput id="unit-weight" v-model="productForm.unitWeight" label="单件重量" :required="dashboardIsWeight" placeholder="如 500g / 1斤" />
              <small>{{ dashboardIsWeight ? '工作台与报表将按「出入库数量 × 单件重量」自动统一折算为重量。' : '选填；补全后将来可在仓库管理切换为按重量统一汇总。' }}</small>
            </div>
            <div v-if="!fish && productIsWeight" class="field">
              <span>重量计量说明</span>
              <input value="斤 / g / kg（按个人设置自动换算）" readonly>
              <small>底层以斤存储，最小精度 0.5g（0.001 斤）。</small>
            </div>
            <label v-if="fish" class="field">品种<input v-model.trim="productForm.variety" :aria-describedby="hasProductHistory ? 'specification-edit-notice' : undefined" required maxlength="100" placeholder="如白花"></label>
            <label v-if="fish" class="field">头数（个 / 斤）<input v-model.number="productForm.headCount" type="number" :aria-describedby="hasProductHistory ? 'specification-edit-notice' : undefined" min="0.001" max="100000" step="0.001" inputmode="decimal" required placeholder="如33.5"></label>
            <label class="field">单价（{{ unitPriceLabel(productIsWeight ? '斤' : productForm.unit, productIsWeight ? 'WEIGHT' : 'COUNT') }}，选填）<input v-model.number="productForm.unitPrice" type="number" min="0" max="9999999999.99" step="0.01" inputmode="decimal" placeholder="未设置"><small>最多两位小数，留空表示未设置。</small></label>
            <div class="field"><label for="warning-weight">库存预警值</label>
              <WeightInput v-if="productIsWeight" id="warning-weight" v-model="productForm.warningLevel" label="库存预警值" allow-zero />
              <input v-else id="warning-weight" v-model.number="productForm.warningLevel" type="number" min="0" max="2147483647" step="1">
            </div>
            <label class="field">商品图片 URL<input v-model.trim="productForm.imageUrl" type="url" maxlength="512" placeholder="https://…"></label>
          </div>
          <label class="field">备注<textarea v-model.trim="productForm.note" rows="2" maxlength="500"></textarea></label>
          <label class="check"><input v-model="productForm.active" type="checkbox"> 启用此商品</label>
        </template>
        <template v-if="editor === 'shelf'">
          <label class="field">货架 / 库位类型
            <AppSelect v-model="shelfForm.storageType" label="货架类型" :disabled="!!editId" :options="storageTypeOptions" />
            <small v-if="editId">已建货架或区域的类型固定，不可更改。</small>
          </label>
          <label class="field">{{ shelfForm.storageType === 'FLOOR_STACK' ? '区域编号' : '货架编号' }}<input v-model.trim="shelfForm.code" :readonly="!!editId" maxlength="32" pattern="[A-Za-z0-9]+" :placeholder="shelfForm.storageType === 'FLOOR_STACK' ? 'D01' : shelfForm.storageType === 'PALLET' ? 'P01' : 'S01'" required></label>
          <label class="field">{{ shelfForm.storageType === 'FLOOR_STACK' ? '区域名称' : '货架名称' }}<input v-model.trim="shelfForm.name" maxlength="100" required :placeholder="shelfForm.storageType === 'FLOOR_STACK' ? '如 干货地堆 A 区' : '如 A 区主货架'"></label>
          <template v-if="shelfForm.storageType === 'FLOOR_STACK'">
            <label class="field">地堆位数量<input v-model.number="floorSlotCount" type="number" min="0" max="100" step="1" required></label>
            <small>地堆位编码自动生成（如 D01-01）。可减少未绑定且无库存的空位，已有货物的地堆位须先解绑。</small>
          </template>
          <template v-else>
            <label class="field">层数<input v-model.number="shelfForm.layerCount" type="number" min="1" max="100" step="1" required></label>
            <template v-if="shelfNeedsCellGrid">
              <div class="code-entry"><label class="field">每层默认{{ shelfCellWord }}数<input v-model.number="cellsPerLayer" type="number" min="0" max="100" step="1"></label><button type="button" class="secondary" @click="layerCells = layerCells.map(() => cellsPerLayer)">应用到全部层</button></div>
              <div class="form-columns"><label v-for="(_, i) in layerCells" :key="i" class="field">第 {{ i + 1 }} 层{{ shelfCellWord }}数<input v-model.number="layerCells[i]" type="number" min="0" max="100" step="1" required></label></div>
              <small>库位编码按编号、层、位自动生成。可减少未绑定且无库存的空位，已有货物的库位须先解绑。保留库位不重新编号，新增库位使用新编号。</small>
            </template>
            <small v-else>隔板货架每层对应 1 个库位。减少层数时须确保被删层未绑定商品且无库存。</small>
          </template>
        </template>
        <template v-if="editor === 'count'">
          <p class="muted">当前重量 {{ weightText(countForm.expectedQuantity) }} · {{ pieceText(countForm.expectedPieceCount) }}。请填写实际清点的个数，重量保持不变。</p>
          <label class="field">实际个数（个）<input v-model.number="countForm.pieceCount" type="number" inputmode="numeric" :min="countForm.expectedQuantity > 0 ? 1 : 0" :max="countForm.expectedQuantity > 0 ? 2147483647 : 0" step="1" required placeholder="请输入实际个数"></label>
          <label class="field">盘点说明<textarea v-model.trim="countForm.note" required maxlength="500" rows="2" placeholder="填写期初盘点或调整原因"></textarea></label>
        </template>
        <template v-if="editor === 'slot'">
          <template v-if="slots.find(slot => slot.id === editId)?.productId">
            <p>{{ slots.find(slot => slot.id === editId)?.productName }} · {{ weightText(slots.find(slot => slot.id === editId)?.quantity ?? 0, slots.find(slot => slot.id === editId)?.unit, slots.find(slot => slot.id === editId)?.measureType) }}</p>
            <button type="button" class="secondary" @click="slotAction(slots.find(slot => slot.id === editId)!, 'unbind')">解绑商品，剩余库存全部出库</button>
          </template>
          <label v-else class="field">绑定商品
            <AppSelect v-model="slotForm.productId" label="绑定商品" required :options="[{ value: null, label: fish ? '请选择鱼胶规格' : '请选择商品', disabled: true },
              ...products.filter(p => p.active || p.id === slotForm.productId).map(p => ({ value: p.id, label: p.name, description: p.sku + (p.specification ? ' · ' + p.specification : '') }))]" />
          </label>
        </template>
      </fieldset>
      <p v-if="error" class="error" role="alert">{{ error }}</p>
      <div class="dialog-foot"><button type="button" class="secondary" :disabled="busy || !!pendingUnbind" @click="close">取消</button><button class="primary" :disabled="busy">{{ busy ? '保存中…' : '保存' }}</button></div>
    </form>
  </dialog>
</template>
