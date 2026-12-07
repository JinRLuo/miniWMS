<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { Boxes, ChevronDown, ChevronUp, Download, Grid2X2, Info, List, Plus, Printer, QrCode, Search, X } from 'lucide-vue-next'
import { api, ApiError, errorMessage } from '../api'
import FishShelfBoard from './FishShelfBoard.vue'
import AppSelect from './AppSelect.vue'
import WeightInput from './WeightInput.vue'
import { useWeight } from '../weight'
import { includes, pieceText, requestId, type Account, type Product, type Shelf, type Slot, type Warehouse } from '../model'

const props = defineProps<{
  page: string; lowStockRequest?: number; products: Product[]; shelves: Shelf[]; slots: Slot[]; user: Account; mobile: boolean; warehouse: Warehouse
}>()
const emit = defineEmits<{ changed: []; history: [slot: string]; stock: [slotId: number, mode: 'IN' | 'OUT']; locked: [value: boolean] }>()
const fish = computed(() => props.warehouse.type === 'FISH_MAW')
const { weightText, priceUnit, unitPriceText } = useWeight()
const slotLabel = computed(() => fish.value ? '格子' : '货架层')
const defaultLayerCount = fish.value ? 3 : 4
const defaultCellsPerLayer = 2
const layerCells = ref<number[]>([])
const cellsPerLayer = ref(defaultCellsPerLayer)
const search = ref('')
const shelfFilter = ref<number | ''>('')
const slotState = ref('ALL')
const lowOnly = ref(false)
const visual = ref(fish.value)
const inventoryMode = ref<'product' | 'slot'>(fish.value ? 'slot' : 'product')
const expanded = ref<number | null>(null)
const busy = ref(false)
const error = ref('')
const actionSlot = ref<Slot>()
const actionProduct = ref<Product>()
const unbindPieces = ref<number | ''>('')
const actionNote = ref('')
const pendingUnbind = ref<{ path: string; body: Record<string, unknown> }>()
watch(() => busy.value || !!pendingUnbind.value, value => emit('locked', value), { flush: 'sync' })
onBeforeUnmount(() => emit('locked', false))
const editor = ref<'product' | 'product-delete' | 'shelf' | 'slot' | 'count' | 'unbind' | 'delete' | 'qr' | null>(null)
const dialog = ref<HTMLDialogElement>()
const editId = ref<number | null>(null)
const editCode = ref('')
const qrSlots = ref<Slot[]>([])
const printSheet = ref<HTMLDivElement>()
const printing = ref(false)
const productForm = ref({ sku: '', name: '', barcode: '', category: '', specification: '', unit: '件', imageUrl: '', warningLevel: null as number | null | '', active: true, note: '', variety: '', headCount: null as number | null, unitPrice: null as number | null | '' })
const shelfForm = ref({ code: '', name: '', layerCount: defaultLayerCount })
const countForm = ref({ productId: null as number | null, pieceCount: '' as number | '', expectedQuantity: 0, expectedPieceCount: null as number | null, note: '' })
const slotForm = ref({ productId: null as number | null, active: true })
const editedProduct = computed(() => props.products.find(product => product.id === editId.value))
const hasProductHistory = computed(() => fish.value && !!editedProduct.value?.specificationLocked)
function productDeletionReason(product: Product) {
  if (product.quantity !== 0 || (product.pieceCount != null && product.pieceCount !== 0)) return '请先清空全部库存，再解绑货架后删除'
  if (props.slots.some(slot => slot.productId === product.id)) return '请先解绑全部货架后删除'
  return ''
}
watch(() => shelfForm.value.layerCount, layers => {
  layerCells.value = Array.from({ length: Math.max(0, Math.min(100, Number(layers) || 0)) }, (_, i) => layerCells.value[i] ?? cellsPerLayer.value)
})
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
    (slotState.value === 'STOCKED' && s.active && s.quantity > 0) ||
    (slotState.value === 'BOUND' && s.active && s.productId !== null && s.quantity === 0) ||
    (slotState.value === 'EMPTY' && s.active && s.productId === null) ||
    (slotState.value === 'INACTIVE' && !s.active))))
const visibleShelves = computed(() => props.shelves.filter(s => !shelfFilter.value || s.id === shelfFilter.value))
watch(() => props.page, () => { search.value = variety.value = ''; shelfFilter.value = ''; lowOnly.value = false; slotState.value = 'ALL'; expanded.value = null })

async function open(kind: typeof editor.value) {
  error.value = ''
  editor.value = kind
  await nextTick()
  if (dialog.value && !dialog.value.open) dialog.value.showModal()
}
async function print() {
  if (printing.value || !printSheet.value) return
  printing.value = true
  error.value = ''
  try {
    await Promise.all([...printSheet.value.querySelectorAll('img')].map(image => image.decode()))
    window.print()
  } catch {
    error.value = '二维码加载失败，请重新打开标签后再打印。'
  } finally {
    printing.value = false
  }
}
function close() { if (!busy.value && !pendingUnbind.value) dialog.value?.close() }
function editProduct(p?: Product) {
  editId.value = p?.id ?? null
  productForm.value = { sku: p?.sku ?? '', name: p?.name ?? '', barcode: p?.barcode ?? '', category: p?.category ?? '',
    specification: p?.specification ?? '', unit: p?.unit ?? (fish.value ? '斤' : '件'), imageUrl: p?.imageUrl ?? '',
    warningLevel: p?.warningLevel ?? null, active: p?.active ?? true, note: p?.note ?? '', variety: p?.variety ?? '', headCount: p?.headCount ?? null, unitPrice: p?.unitPrice ?? null }
  void open('product')
}
function deleteProduct(product: Product) {
  if (productDeletionReason(product)) return
  actionProduct.value = { ...product }
  void open('product-delete')
}
async function confirmProductDeletion() {
  if (busy.value || !actionProduct.value) return
  busy.value = true
  error.value = ''
  try {
    await api('/products/' + actionProduct.value.id, undefined, 'DELETE')
    dialog.value?.close()
    emit('changed')
  } catch (e) {
    error.value = errorMessage(e)
    if (e instanceof ApiError && [404, 409].includes(e.status)) emit('changed')
  } finally { busy.value = false }
}
function editShelf(s?: Shelf) {
  editId.value = s?.id ?? null
  if (!s) cellsPerLayer.value = defaultCellsPerLayer
  shelfForm.value = { code: s?.code ?? '', name: s?.name ?? '', layerCount: s?.layerCount ?? defaultLayerCount }
  layerCells.value = Array.from({ length: s?.layerCount ?? defaultLayerCount }, (_, i) => s ? props.slots.filter(slot => slot.shelfId === s.id && slot.layerNo === i + 1).length : cellsPerLayer.value)
  void open('shelf')
}
function editSlot(s: Slot) {
  editId.value = s.id
  editCode.value = s.code
  slotForm.value = { productId: s.productId, active: fish.value ? true : s.active }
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
  if (editor.value === 'unbind' && !pendingUnbind.value) {
    if (slot.pieceCount == null && slot.quantity > 0 && (!Number.isInteger(unbindPieces.value) || Number(unbindPieces.value) <= 0)) {
      error.value = '请填写格子中实际剩余个数'; return
    }
    pendingUnbind.value = { path: '/slots/' + slot.id + '/unbind', body: {
      requestId: requestId(), productId: slot.productId, expectedQuantity: slot.quantity, expectedPieceCount: slot.pieceCount,
      ...(slot.pieceCount == null && slot.quantity > 0 ? { pieceCount: Number(unbindPieces.value) } : {}), note: actionNote.value.trim(),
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
  if (busy.value || !editor.value || ['qr', 'unbind', 'delete', 'product-delete'].includes(editor.value)) return
  busy.value = true
  error.value = ''
  const path = editor.value === 'product' ? '/products' : editor.value === 'shelf' ? '/shelves' : '/slots'
  const body = editor.value === 'product' ? { ...productForm.value, warehouseId: props.warehouse.id,
    sku: productForm.value.sku || (fish.value ? 'YJ-' + requestId().slice(0, 12).toUpperCase() : ''),
    name: fish.value ? productForm.value.variety + ' · ' + productForm.value.headCount + '头' : productForm.value.name,
    unitPrice: fish.value && productForm.value.unitPrice !== '' ? productForm.value.unitPrice : null,
    warningLevel: productForm.value.warningLevel === '' ? null : productForm.value.warningLevel }
    : editor.value === 'shelf' ? { ...shelfForm.value, warehouseId: props.warehouse.id, cellCounts: fish.value ? layerCells.value : undefined } : editor.value === 'count' ? countForm.value : slotForm.value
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
  <section :class="['panel', { 'shelf-management': page === 'shelves' && fish }]">
    <div class="toolbar">
      <label class="searchbox"><Search :size="17" /><input v-model="search" :placeholder="specView ? '搜索规格名、头数或 SKU' : fish ? '搜索货架、格子编号、品种或头数' : page === 'products' || (page === 'inventory' && inventoryMode === 'product') ? '搜索商品名、SKU 或条码' : '搜索货架编号、商品或 SKU'" aria-label="搜索"></label>
      <AppSelect v-if="page === 'shelves' || (page === 'inventory' && inventoryMode === 'slot')" v-model="shelfFilter" label="按货架筛选"
        :options="[{ value: '', label: '全部货架' }, ...shelves.map(s => ({ value: s.id, label: s.code + ' · ' + s.name }))]" />
      <AppSelect v-if="specView" v-model="variety" label="按品种筛选"
        :options="[{ value: '', label: '全部品种' }, ...varieties.map(name => ({ value: name, label: name }))]" />
      <AppSelect v-if="(page === 'shelves' && fish) || (page === 'inventory' && inventoryMode === 'slot')" v-model="slotState" :label="'按' + slotLabel + '状态筛选'"
        :options="[{ value: 'ALL', label: '全部状态' }, { value: 'STOCKED', label: '有库存' }, { value: 'BOUND', label: '待入库' }, { value: 'EMPTY', label: '未绑定' }, { value: 'INACTIVE', label: '已停用' }]" />
      <label v-if="page === 'inventory' && inventoryMode === 'product'" class="check"><input v-model="lowOnly" type="checkbox"> 仅低库存</label>
      <div class="toolbar-end">
        <div v-if="page === 'inventory'" class="tabs compact">
          <button :class="{ selected: inventoryMode === 'product' }" @click="inventoryMode = 'product'">{{ fish ? '按规格' : '按商品' }}</button>
          <button :class="{ selected: inventoryMode === 'slot' }" @click="inventoryMode = 'slot'">按{{ slotLabel }}</button>
        </div>
        <button v-if="page === 'products' && admin" class="primary" @click="editProduct()"><Plus :size="17" /> {{ fish ? '新增鱼胶规格' : '新增商品' }}</button>
        <template v-if="page === 'shelves'">
          <button class="secondary" @click="visual = !visual"><component :is="visual ? List : Grid2X2" :size="16" />{{ visual ? '列表' : '货架图' }}</button>
          <button v-if="admin" class="secondary" :disabled="!filteredSlots.length" @click="printLabels(filteredSlots)"><Printer :size="16" />打印标签</button>
          <button v-if="admin" class="primary" @click="editShelf()"><Plus :size="17" /> 新增货架</button>
        </template>
      </div>
    </div>
    <div v-if="page === 'shelves' && !fish && visibleShelves.length" class="shelf-strip">
      <div v-for="s in visibleShelves" :key="s.id">
        <strong>{{ s.code }}</strong><span>{{ s.name }} · {{ s.layerCount }} 层<span v-if="fish"> · {{ slots.filter(slot => slot.shelfId === s.id).length }} 格</span></span>
        <button v-if="admin" class="text-button" @click="editShelf(s)">编辑</button>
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
            <th scope="col">单价</th>
          </template>
          <template v-else><th scope="col">商品</th><th scope="col">条码</th><th scope="col">分类 / 规格</th><th scope="col">总库存</th></template>
          <th scope="col">预警值</th><th scope="col">状态</th><th scope="col">操作</th>
        </tr></thead>
        <tbody role="rowgroup">
          <template v-for="p in filteredProducts" :key="p.id">
            <tr role="row">
              <td role="cell"><div class="object-cell"><img v-if="p.imageUrl" :src="p.imageUrl" alt="" loading="lazy" referrerpolicy="no-referrer">
                <span v-else class="product-icon"><Boxes :size="17" /></span><div>{{ fish ? p.variety || p.name : p.name }}<small class="code">{{ p.sku }}</small></div></div></td>
              <td v-if="!fish" role="cell" data-label="条码">{{ p.barcode || '—' }}</td>
              <td role="cell" :data-label="fish ? '头数' : '分类 / 规格'">{{ fish ? (p.headCount == null ? '—' : p.headCount + '头') : [p.category, p.specification].filter(Boolean).join(' / ') || '—' }}</td>
              <td role="cell" :data-label="fish ? '重量' : '总库存'"><strong>{{ weightText(p.quantity, p.unit) }}</strong><small v-if="fish">{{ pieceText(p.pieceCount) }}</small></td>
              <td v-if="fish" role="cell" data-label="单价">{{ unitPriceText(p.unitPrice) }}</td>
              <td role="cell" data-label="预警值">{{ p.warningLevel === null ? '—' : weightText(p.warningLevel, p.unit) }}</td>
              <td role="cell" data-label="状态"><span :class="['badge', !p.active ? 'neutral' : isLow(p) ? 'out' : 'in']">{{ !p.active ? '已停用' : isLow(p) ? '低库存' : '启用' }}</span></td>
              <td role="cell"><div class="row-actions"><button class="text-button" :aria-expanded="expanded === p.id" @click="expanded = expanded === p.id ? null : p.id">库位分布</button>
                <button v-if="page === 'products' && admin" class="text-button" @click="editProduct(p)">编辑</button>
                <button v-if="page === 'products' && admin" class="text-button" :disabled="!!productDeletionReason(p)" :title="productDeletionReason(p) || '删除后保留历史出入库记录'" @click="deleteProduct(p)">删除</button></div></td>
            </tr>
            <tr v-if="expanded === p.id" class="distribution" role="row"><td colspan="7" role="cell">
              <strong>{{ slotLabel }}分布</strong>
              <div v-for="slot in slots.filter(s => s.productId === p.id)" :key="slot.id"><span class="code">{{ slot.code }}</span> {{ weightText(slot.quantity, p.unit) }}<span v-if="fish"> · {{ pieceText(slot.pieceCount) }}</span><button v-if="fish && admin" class="text-button" @click="countSlot(slot)">盘点个数</button></div>
              <span v-if="!slots.some(s => s.productId === p.id)" class="muted">暂无绑定{{ slotLabel }}。</span>
            </td></tr>
          </template>
        </tbody>
      </table>
      <p v-else class="empty">没有符合条件的商品。</p>
    </div>
    <FishShelfBoard v-else-if="page === 'shelves' && visual && fish" :shelves="visibleShelves" :slots="slots"
      :matching-slots="filteredSlots" :filtering="!!search.trim() || slotState !== 'ALL'" :admin="admin"
      @edit-shelf="editShelf" @edit-slot="editSlot" @count="countSlot" @unbind="slot => slotAction(slot, 'unbind')" @delete="slot => slotAction(slot, 'delete')" @print="printLabels" @history="code => $emit('history', code)" @stock="(id, mode) => $emit('stock', id, mode)" />
    <div v-else-if="page === 'shelves' && visual && filteredSlots.length" class="shelf-visual">
      <div v-for="s in visibleShelves.filter(s => filteredSlots.some(slot => slot.shelfId === s.id))" :key="s.id" class="shelf-rack">
        <h3>{{ s.code }} · {{ s.name }}</h3>
        <div v-for="slot in filteredSlots.filter(slot => slot.shelfId === s.id)" :key="slot.id" class="rack-layer">
          <strong class="code">{{ slot.code }}</strong><span>{{ slot.productName ?? '未绑定' }}</span><b>{{ weightText(slot.quantity, slot.unit) }}</b>
          <button v-if="admin" class="text-button" @click="editSlot(slot)">编辑</button>
        </div>
      </div>
    </div>
    <div v-else class="table-scroll">
      <table v-if="filteredSlots.length" role="table">
        <thead role="rowgroup"><tr role="row"><th scope="col">{{ slotLabel }}</th><th scope="col">商品</th><th v-if="fish" scope="col">单价</th><th scope="col">当前库存</th><th scope="col">状态</th><th scope="col">操作</th></tr></thead>
        <tbody role="rowgroup"><tr v-for="slot in filteredSlots" :key="slot.id" role="row">
          <td role="cell" class="code">{{ slot.code }}</td>
          <td role="cell" data-label="商品">{{ slot.productName ?? '—' }}<small v-if="slot.sku">{{ slot.sku }}</small></td>
          <td v-if="fish" role="cell" data-label="单价">{{ slot.productId ? unitPriceText(slot.unitPrice) : '—' }}</td>
          <td role="cell" data-label="当前库存"><strong>{{ weightText(slot.quantity, slot.unit) }}</strong><small v-if="fish && slot.headCount">{{ pieceText(slot.pieceCount) }}</small></td>
          <td role="cell" data-label="状态"><span :class="['badge', slot.active && slot.productId !== null ? 'in' : 'neutral']">{{ !slot.active ? '已停用' : slot.productId === null ? '空闲' : '已绑定' }}</span></td>
          <td role="cell"><div class="row-actions">
            <button class="text-button" @click="$emit('history', slot.code)">流水</button>
            <button v-if="fish && admin && slot.productId" class="text-button" @click="countSlot(slot)">盘点个数</button>
            <button v-if="fish && admin && slot.productId" class="text-button" @click="slotAction(slot, 'unbind')">解绑商品</button>
            <button v-if="fish && admin && !slot.productId && slot.quantity === 0" class="text-button" @click="slotAction(slot, 'delete')">删除空格</button>
            <button v-if="page === 'shelves' && admin" class="text-button" @click="editSlot(slot)">{{ slot.productId === null ? '绑定商品' : '编辑' }}</button>
            <button v-if="page === 'shelves' && !mobile" class="text-button" @click="printLabels([slot])"><QrCode :size="16" /> 二维码</button>
          </div></td>
        </tr></tbody>
      </table>
      <p v-else class="empty">没有符合条件的{{ slotLabel }}。</p>
    </div>
  </section>

  <dialog ref="dialog" :class="{ 'qr-dialog': editor === 'qr' }" @close="editor = null" @cancel="event => { if (busy || pendingUnbind) event.preventDefault() }">
    <div class="dialog-head">
      <h2>{{ editor === 'product' ? (editId ? (fish ? '编辑鱼胶规格' : '编辑商品') : (fish ? '新增鱼胶规格' : '新增商品')) : editor === 'product-delete' ? (fish ? '删除鱼胶规格' : '删除商品') : editor === 'shelf' ? (editId ? '编辑货架' : '新增货架') : editor === 'unbind' ? '解绑商品 · ' + editCode : editor === 'delete' ? '删除空格 · ' + editCode : editor === 'count' ? '盘点个数 · ' + editCode : editor === 'slot' ? slotLabel + ' ' + editCode : '货架二维码标签' }}</h2>
      <button class="icon-button" aria-label="关闭" :disabled="busy || !!pendingUnbind" @click="close"><X :size="20" /></button>
    </div>
    <template v-if="editor === 'qr'">
      <div class="label-grid">
        <article v-for="slot in qrSlots" :key="slot.id" class="qr-label">
          <img :src="'/api/slots/' + slot.id + '/qrcode'" :alt="slot.code + ' 二维码'">
          <strong class="code">{{ slot.code }}</strong>
          <a class="text-button qr-download" :href="'/api/slots/' + slot.id + '/qrcode'" :download="slot.code + '.png'"><Download :size="15" /> 下载</a>
        </article>
      </div>
      <p v-if="error" class="error panel-message" role="alert">{{ error }}</p>
      <div class="dialog-foot"><button class="secondary" @click="close">关闭</button><button class="primary" :disabled="printing" @click="print"><Printer :size="17" /> {{ printing ? '正在准备…' : '打印标签' }}</button></div>
    </template>
    <form v-else-if="editor === 'product-delete'" class="form-stack dialog-form" @submit.prevent="confirmProductDeletion">
      <p>确认删除 <strong>{{ actionProduct?.name }}</strong>？仅可删除库存为空且已解绑全部货架的{{ fish ? '鱼胶规格' : '商品' }}。</p>
      <p class="muted">删除后不再显示在商品列表和库存查询中，之前的出入库记录、移库记录和报表仍会保留。</p>
      <p v-if="error" class="error" role="alert">{{ error }}</p>
      <div class="dialog-foot"><button type="button" class="secondary" :disabled="busy" @click="close">取消</button><button class="primary" :disabled="busy">{{ busy ? '删除中…' : '确认删除' }}</button></div>
    </form>
    <form v-else-if="editor === 'unbind' || editor === 'delete'" class="form-stack dialog-form" @submit.prevent="confirmSlotAction">
      <template v-if="actionSlot">
        <p v-if="editor === 'unbind'">解绑 <strong>{{ actionSlot.productName }}</strong> 后，将自动出库该格子全部 <strong>{{ weightText(actionSlot.quantity) }} · {{ pieceText(actionSlot.pieceCount) }}</strong>，保留出库流水，格子恢复为空格。</p>
        <p v-else>删除空格 <strong>{{ actionSlot.code }}</strong> 后，格子从货架中移除，原二维码失效。已有历史流水仍可查询，其他格子编号保持不变。</p>
        <fieldset :disabled="busy || !!pendingUnbind">
          <label v-if="editor === 'unbind' && actionSlot.pieceCount == null && actionSlot.quantity > 0" class="field">实际剩余个数（个）<input v-model.number="unbindPieces" type="number" min="1" max="2147483647" step="1" required placeholder="原库存未记录个数，请实际清点后填写"></label>
          <label v-if="editor === 'unbind'" class="field">解绑说明（选填）<textarea v-model.trim="actionNote" rows="2" maxlength="450"></textarea></label>
        </fieldset>
      </template>
      <p v-if="error" class="error" role="alert">{{ error }}</p>
      <div class="dialog-foot"><button type="button" class="secondary" :disabled="busy || !!pendingUnbind" @click="close">取消</button><button class="primary" :disabled="busy">{{ busy ? '处理中…' : pendingUnbind ? '重试并确认解绑结果' : editor === 'unbind' ? '确认全部出库并解绑' : '确认删除空格' }}</button></div>
    </form>
    <form v-else class="form-stack dialog-form" @submit.prevent="save">
      <fieldset :disabled="busy">
        <template v-if="editor === 'product'">
          <div v-if="hasProductHistory" id="specification-edit-notice" class="specification-lock-notice" role="note">
            <Info :size="18" aria-hidden="true" />
            <div><strong>品种、头数和单价均可修改</strong><p>修改品种或头数会同步更新商品名称及历史记录的规格显示和筛选，不改变库存重量、实际个数及出入库数量。</p></div>
          </div>
          <div class="form-columns">
            <label class="field">{{ fish ? '规格编号（留空自动生成）' : 'SKU 编号' }}<input v-model.trim="productForm.sku" :required="!fish" maxlength="64"></label>
            <label v-if="!fish" class="field">商品名称<input v-model.trim="productForm.name" required maxlength="160"></label>
            <label v-if="!fish" class="field">商品条码<input v-model.trim="productForm.barcode" maxlength="80"></label>
            <label v-if="!fish" class="field">分类<input v-model.trim="productForm.category" maxlength="80"></label>
            <label v-if="!fish" class="field">规格<input v-model.trim="productForm.specification" maxlength="100"></label>
            <label v-if="!fish" class="field">单位<input v-model.trim="productForm.unit" required maxlength="16"></label>
            <label v-if="fish" class="field">品种<input v-model.trim="productForm.variety" :aria-describedby="hasProductHistory ? 'specification-edit-notice' : undefined" required maxlength="100" placeholder="如白花"></label>
            <label v-if="fish" class="field">头数（个 / 斤）<input v-model.number="productForm.headCount" type="number" :aria-describedby="hasProductHistory ? 'specification-edit-notice' : undefined" min="0.001" max="100000" step="0.001" inputmode="decimal" required placeholder="如33.5"></label>
            <label v-if="fish" class="field">单价（{{ priceUnit }}）<input v-model.number="productForm.unitPrice" type="number" min="0" max="9999999999.99" step="0.01" inputmode="decimal" placeholder="未设置"><small>最多两位小数。</small></label>
            <div class="field"><label for="warning-weight">库存预警值</label>
              <WeightInput v-if="fish" id="warning-weight" v-model="productForm.warningLevel" label="库存预警值" allow-zero />
              <input v-else id="warning-weight" v-model.number="productForm.warningLevel" type="number" min="0" max="2147483647" step="1">
            </div>
            <label class="field">商品图片 URL<input v-model.trim="productForm.imageUrl" type="url" maxlength="512" placeholder="https://…"></label>
          </div>
          <label class="field">备注<textarea v-model.trim="productForm.note" rows="2" maxlength="500"></textarea></label>
          <label class="check"><input v-model="productForm.active" type="checkbox"> 启用此商品</label>
        </template>
        <template v-if="editor === 'shelf'">
          <label class="field">货架编号<input v-model.trim="shelfForm.code" :readonly="!!editId" maxlength="32" pattern="[A-Za-z0-9]+" placeholder="S01" required></label>
          <label class="field">货架名称<input v-model.trim="shelfForm.name" maxlength="100" required></label>
          <label class="field">层数<input v-model.number="shelfForm.layerCount" type="number" min="1" max="100" step="1" required></label>
          <template v-if="fish">
            <div class="code-entry"><label class="field">每层默认格数<input v-model.number="cellsPerLayer" type="number" min="0" max="100" step="1"></label><button type="button" class="secondary" @click="layerCells = layerCells.map(() => cellsPerLayer)">应用到全部层</button></div>
            <div class="form-columns"><label v-for="(_, i) in layerCells" :key="i" class="field">第 {{ i + 1 }} 层格数<input v-model.number="layerCells[i]" type="number" min="0" max="100" step="1" required></label></div>
            <small>格子编码按货架、层、格自动生成。可减少未绑定且无库存的空格，已有货物的格子须先解绑。保留格子不重新编号，新增格子使用新编号。</small>
          </template>
        </template>
        <template v-if="editor === 'count'">
          <p class="muted">当前重量 {{ weightText(countForm.expectedQuantity) }} · {{ pieceText(countForm.expectedPieceCount) }}。请填写实际清点的个数，重量保持不变。</p>
          <label class="field">实际个数（个）<input v-model.number="countForm.pieceCount" type="number" inputmode="numeric" :min="countForm.expectedQuantity > 0 ? 1 : 0" :max="countForm.expectedQuantity > 0 ? 2147483647 : 0" step="1" required placeholder="请输入实际个数"></label>
          <label class="field">盘点说明<textarea v-model.trim="countForm.note" required maxlength="500" rows="2" placeholder="填写期初盘点或调整原因"></textarea></label>
        </template>
        <template v-if="editor === 'slot'">
          <template v-if="fish && slots.find(slot => slot.id === editId)?.productId">
            <p>{{ slots.find(slot => slot.id === editId)?.productName }} · {{ weightText(slots.find(slot => slot.id === editId)?.quantity ?? 0) }}</p>
            <button type="button" class="secondary" @click="slotAction(slots.find(slot => slot.id === editId)!, 'unbind')">解绑商品，剩余库存全部出库</button>
          </template>
          <label v-else class="field">绑定商品
            <AppSelect v-model="slotForm.productId" label="绑定商品" :required="fish" :options="[{ value: null, label: fish ? '请选择鱼胶规格' : '未绑定', disabled: fish },
              ...products.filter(p => p.active || p.id === slotForm.productId).map(p => ({ value: p.id, label: p.name, description: p.sku }))]" />
          </label>
          <label v-if="!fish" class="check"><input v-model="slotForm.active" type="checkbox"> 启用此{{ slotLabel }}</label>
        </template>
      </fieldset>
      <p v-if="error" class="error" role="alert">{{ error }}</p>
      <div class="dialog-foot"><button type="button" class="secondary" :disabled="busy || !!pendingUnbind" @click="close">取消</button><button class="primary" :disabled="busy">{{ busy ? '保存中…' : '保存' }}</button></div>
    </form>
  </dialog>
  <Teleport to="body">
    <div v-if="editor === 'qr'" ref="printSheet" class="qr-print-sheet" aria-hidden="true">
      <article v-for="slot in qrSlots" :key="slot.id" class="qr-print-page">
        <img :src="'/api/slots/' + slot.id + '/qrcode'" alt="">
        <strong>{{ slot.code }}</strong>
      </article>
    </div>
  </Teleport>
</template>
