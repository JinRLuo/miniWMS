<script setup lang="ts">
import { computed, nextTick, ref } from 'vue'
import { ArrowDownLeft, ArrowUpRight, Boxes, ClipboardList, Pencil, Printer, QrCode, Trash2, X } from 'lucide-vue-next'
import { convertedWeight, decimal, isWeightItem, pieceText, storageSlotLabel, storageTypeLabel, warehouseDashboardUnit, type MeasureType, type Shelf, type Slot, type StorageType, type Warehouse } from '../model'
import { useWeight } from '../weight'

const { unitLabel, formatWeight, weightText, displayUnit, unitPriceText } = useWeight()

const props = defineProps<{
  shelves: Shelf[]; slots: Slot[]; matchingSlots: Slot[]; filtering: boolean; admin: boolean; warehouse?: Warehouse
}>()
const emit = defineEmits<{
  editShelf: [shelf: Shelf]; deleteShelf: [shelf: Shelf]; editSlot: [slot: Slot]; count: [slot: Slot]; unbind: [slot: Slot]; delete: [slot: Slot]; print: [slots: Slot[]]
  history: [code: string]; stock: [slotId: number, mode: 'IN' | 'OUT']
}>()

const selectedId = ref<number>()
const drawer = ref<HTMLDialogElement>()
const selected = computed(() => props.slots.find(slot => slot.id === selectedId.value))
const matchingIds = computed(() => new Set(props.matchingSlots.map(slot => slot.id)))
const shelfType = (shelf: Shelf): StorageType => shelf.storageType ?? (props.warehouse?.type === 'FISH_MAW' ? 'GRID_RACK' : 'SHELF_LAYER')
const slotType = (slot: Slot): StorageType => slot.storageType ?? (props.warehouse?.type === 'FISH_MAW' ? 'GRID_RACK' : 'SHELF_LAYER')
const dashboardIsWeight = computed(() => warehouseDashboardUnit(props.warehouse) === 'WEIGHT')

function unitTotals(slots: Slot[]) {
  if (dashboardIsWeight.value) {
    let total = 0
    for (const slot of slots) {
      if (!slot.productId || slot.quantity <= 0) continue
      const factor = isWeightItem(slot) ? 1 : (slot.unitWeight ?? 0)
      total = decimal(total + slot.quantity * factor)
    }
    return total > 0 ? [{ unit: '斤', measureType: 'WEIGHT' as MeasureType, total }] : []
  }
  let total = 0
  for (const slot of slots) {
    if (!slot.productId || slot.quantity <= 0) continue
    total = decimal(total + slot.quantity)
  }
  return total > 0 ? [{ unit: '件', measureType: 'COUNT' as MeasureType, total }] : []
}

const slotsByShelf = computed(() => {
  const grouped = new Map<number, Slot[]>()
  for (const slot of props.slots) {
    const cells = grouped.get(slot.shelfId) ?? []
    cells.push(slot)
    grouped.set(slot.shelfId, cells)
  }
  return grouped
})

const racks = computed(() => props.shelves.map(shelf => {
  const type = shelfType(shelf)
  const slots = (slotsByShelf.value.get(shelf.id) ?? []).slice().sort((a, b) => a.layerNo - b.layerNo || a.cellNo - b.cellNo)
  const layers = Array.from({ length: shelf.layerCount }, (_, index) => {
    const no = shelf.layerCount - index
    return { no, slots: slots.filter(slot => slot.layerNo === no).sort((a, b) => a.cellNo - b.cellNo) }
  })
  return {
    shelf,
    type,
    typeLabel: storageTypeLabel[type],
    slotTerm: storageSlotLabel[type],
    slots,
    layers,
    occupied: slots.filter(slot => slot.quantity > 0).length,
    totals: unitTotals(slots),
  }
}).filter(rack => !props.filtering || rack.slots.some(slot => matchingIds.value.has(slot.id))))

const shownSlots = computed(() => racks.value.flatMap(rack => rack.slots))
const occupied = computed(() => shownSlots.value.filter(slot => slot.quantity > 0).length)
const boardTotals = computed(() => unitTotals(shownSlots.value))
const status = (slot: Slot) => slot.quantity > 0 ? '有库存' : slot.productId ? '待入库' : '空位'
const cellLabel = (slot: Slot) => [
  slot.code,
  slot.productName || '空位',
  slot.productId ? weightText(slot.quantity, slot.unit, slot.measureType) + (slot.headCount != null ? '，' + pieceText(slot.pieceCount) : '') : '',
  status(slot),
].filter(Boolean).join('，')

function locationSummary(slot: Slot) {
  const shelf = props.shelves.find(item => item.id === slot.shelfId)
  const type = slotType(slot)
  if (type === 'FLOOR_STACK') return `${shelf?.name ?? ''} · ${storageTypeLabel[type]} · 第${slot.cellNo}号`
  if (type === 'SHELF_LAYER') return `${shelf?.name ?? ''} · ${storageTypeLabel[type]} · 第${slot.layerNo}层`
  return `${shelf?.name ?? ''} · ${storageTypeLabel[type]} · 第${slot.layerNo}层 · 第${slot.cellNo}位`
}

async function inspect(slot: Slot) {
  selectedId.value = slot.id
  await nextTick()
  drawer.value?.showModal()
}
function close() { drawer.value?.close() }
function editSelected() { if (selected.value) { close(); emit('editSlot', selected.value) } }
function slotAction(kind: 'unbind' | 'delete') {
  if (selected.value) {
    close()
    if (kind === 'unbind') emit('unbind', selected.value)
    else emit('delete', selected.value)
  }
}
function countSelected() { if (selected.value) { close(); emit('count', selected.value) } }
function printSelected() { if (selected.value) { close(); emit('print', [selected.value]) } }
function historySelected() { if (selected.value) { close(); emit('history', selected.value.code) } }
function stockSelected(mode: 'IN' | 'OUT') { if (selected.value) { close(); emit('stock', selected.value.id, mode) } }
</script>

<template>
  <div class="rack-board">
    <div class="rack-board-overview">
      <div class="rack-board-totals" aria-live="polite">
        <span><strong>{{ racks.length }}</strong> 个货架 / 区域</span>
        <span><strong>{{ shownSlots.length }}</strong> 个库位</span>
        <span><strong>{{ occupied }}</strong> 个有库存</span>
        <span v-if="boardTotals.length" class="rack-board-weight">
          合计
          <template v-for="(item, index) in boardTotals" :key="item.measureType + ':' + item.unit">
            <span v-if="index > 0" class="rack-total-sep">·</span>
            <strong>{{ formatWeight(item.total, item.unit, item.measureType) }}</strong> {{ displayUnit(item.unit, item.total, item.measureType) }}
          </template>
        </span>
        <span v-if="filtering" class="rack-match-count">{{ matchingSlots.length }} 位匹配</span>
      </div>
      <div class="rack-board-legend" aria-label="库位状态">
        <span><i class="stocked"></i>有库存</span><span><i class="bound"></i>待入库</span><span><i></i>空位</span>
      </div>
    </div>
    <div v-if="racks.length" class="rack-board-grid">
      <article v-for="rack in racks" :key="rack.shelf.id" :class="['rack-card', 'rack-type-' + rack.type.toLowerCase()]" :aria-label="rack.shelf.name">
        <header class="rack-card-header">
          <div class="rack-identity">
            <h3 :title="rack.shelf.name">{{ rack.shelf.name }}</h3>
            <span class="rack-code" :title="rack.shelf.code">{{ rack.shelf.code }}</span>
          </div>
          <span class="rack-type-pill">{{ rack.typeLabel }}</span>
          <div v-if="admin" class="rack-card-actions">
            <button class="icon-button" :aria-label="'编辑' + rack.shelf.name" title="编辑货架 / 区域" @click="$emit('editShelf', rack.shelf)"><Pencil :size="14" /></button>
            <button class="icon-button" :aria-label="'打印' + rack.shelf.name + '标签'" title="打印本区标签" @click="$emit('print', rack.slots)"><Printer :size="15" /></button>
            <button class="icon-button shelf-delete" :aria-label="'删除' + rack.shelf.name" title="删除货架 / 区域" @click="$emit('deleteShelf', rack.shelf)"><Trash2 :size="15" /></button>
          </div>
        </header>

        <!-- FLOOR_STACK: flat grid of floor stack spots -->
        <div v-if="rack.type === 'FLOOR_STACK'" class="rack-floor-grid">
          <button v-for="slot in rack.slots" :key="slot.id" type="button"
            :class="['rack-cell', 'rack-floor-cell', { stocked: slot.quantity > 0, bound: slot.productId && slot.quantity === 0, 'not-matched': filtering && !matchingIds.has(slot.id) }]"
            :aria-label="cellLabel(slot)" :title="cellLabel(slot) + ' · 点击查看详情'" @click="inspect(slot)">
            <div class="rack-floor-top">
              <span class="rack-cell-index">{{ String(slot.cellNo).padStart(2, '0') }}</span>
              <strong v-if="slot.productId" class="rack-cell-weight">{{ formatWeight(slot.quantity, slot.unit, slot.measureType) }}<small>{{ displayUnit(slot.unit, slot.quantity, slot.measureType) }}</small></strong>
            </div>
            <span v-if="slot.productId" class="rack-cell-name">{{ slot.productName }}<small v-if="slot.specification">{{ slot.specification }}</small></span>
            <span v-else class="rack-cell-empty">空地堆位</span>
          </button>
          <p v-if="!rack.slots.length" class="rack-empty-note">当前区域暂无地堆位</p>
        </div>

        <!-- SHELF_LAYER: vertical single-slot layers -->
        <div v-else-if="rack.type === 'SHELF_LAYER'" class="rack-card-layers">
          <div v-for="layer in rack.layers" :key="layer.no" class="rack-card-layer">
            <span class="rack-layer-number">{{ layer.no }}层</span>
            <div class="rack-card-cells">
              <button v-for="slot in layer.slots" :key="slot.id" type="button"
                :class="['rack-cell', { stocked: slot.quantity > 0, bound: slot.productId && slot.quantity === 0, 'not-matched': filtering && !matchingIds.has(slot.id) }]"
                :aria-label="cellLabel(slot)" :title="cellLabel(slot) + ' · 点击查看详情'" @click="inspect(slot)">
                <template v-if="slot.productId">
                  <span class="rack-cell-name">{{ slot.productName }}<small>{{ slot.specification || slot.sku }}</small></span>
                  <strong class="rack-cell-weight">{{ formatWeight(slot.quantity, slot.unit, slot.measureType) }}<small>{{ displayUnit(slot.unit, slot.quantity, slot.measureType) }}</small></strong>
                </template>
                <span v-else class="rack-cell-empty">空货架层</span>
              </button>
              <span v-if="!layer.slots.length" class="rack-layer-removed">该层空位已移除</span>
            </div>
          </div>
        </div>

        <!-- GRID_RACK & PALLET: layered multi-slot grid -->
        <div v-else class="rack-card-layers">
          <div v-for="layer in rack.layers" :key="layer.no" :class="['rack-card-layer', { 'single-layer': rack.shelf.layerCount === 1 && rack.type === 'PALLET' }]">
            <span v-if="rack.shelf.layerCount > 1 || rack.type === 'GRID_RACK'" class="rack-layer-number">{{ layer.no }}层</span>
            <div class="rack-card-cells" :style="{ gridTemplateColumns: 'repeat(' + Math.max(layer.slots.length, 1) + ', minmax(0, 1fr))' }">
              <button v-for="slot in layer.slots" :key="slot.id" type="button"
                :class="['rack-cell', { stocked: slot.quantity > 0, bound: slot.productId && slot.quantity === 0, 'not-matched': filtering && !matchingIds.has(slot.id) }]"
                :aria-label="cellLabel(slot)" :title="cellLabel(slot) + ' · 点击查看详情'" @click="inspect(slot)">
                <span class="rack-cell-index">{{ String(slot.cellNo).padStart(2, '0') }}</span>
                <template v-if="slot.productId">
                  <span class="rack-cell-name">
                    {{ slot.variety || slot.productName }}
                    <small v-if="slot.headCount != null">{{ slot.headCount }}头</small>
                    <small v-else-if="slot.specification">{{ slot.specification }}</small>
                  </span>
                  <strong class="rack-cell-weight">{{ formatWeight(slot.quantity, slot.unit, slot.measureType) }}<small>{{ displayUnit(slot.unit, slot.quantity, slot.measureType) }}</small></strong>
                </template>
                <span v-else class="rack-cell-empty">{{ rack.type === 'PALLET' ? '空托盘' : '空格' }}</span>
              </button>
            </div>
          </div>
        </div>

        <footer class="rack-card-footer">
          <span>
            <template v-if="rack.type === 'FLOOR_STACK'">{{ rack.slots.length }} 个地堆位</template>
            <template v-else>{{ rack.shelf.layerCount }}层 · {{ rack.slots.length }}位</template>
          </span>
          <span>{{ rack.occupied }}/{{ rack.slots.length }} 有货</span>
          <strong v-if="rack.totals.length">
            <template v-for="(item, index) in rack.totals" :key="item.measureType + ':' + item.unit">
              <span v-if="index > 0"> · </span>
              {{ formatWeight(item.total, item.unit, item.measureType) }}<small> {{ displayUnit(item.unit, item.total, item.measureType) }}</small>
            </template>
          </strong>
        </footer>
      </article>
    </div>
    <p v-else class="empty">没有符合条件的货架或区域，请调整搜索或筛选条件。</p>
  </div>

  <dialog ref="drawer" class="rack-slot-drawer" aria-labelledby="rack-slot-title" @click="event => { if (event.target === drawer) close() }">
    <template v-if="selected">
      <div class="dialog-head">
        <div>
          <p class="rack-drawer-eyebrow">{{ storageSlotLabel[slotType(selected)] }}详情</p>
          <h2 id="rack-slot-title">{{ selected.code }}</h2>
        </div>
        <button class="icon-button" aria-label="关闭库位详情" @click="close"><X :size="20" /></button>
      </div>
      <div class="rack-drawer-body">
        <div class="rack-drawer-location">
          <span>{{ locationSummary(selected) }}</span>
          <span class="badge" :class="selected.quantity > 0 ? 'in' : 'neutral'">{{ status(selected) }}</span>
        </div>
        <template v-if="selected.productId">
          <h3 class="rack-drawer-product">{{ selected.productName }}</h3>
          <div class="rack-drawer-stock">
            <strong>{{ formatWeight(selected.quantity, selected.unit, selected.measureType) }}<small>{{ displayUnit(selected.unit, selected.quantity, selected.measureType) }}</small></strong>
            <span v-if="selected.headCount != null">{{ pieceText(selected.pieceCount) }}</span>
            <span v-else-if="convertedWeight(selected.quantity, selected) != null">合 {{ weightText(convertedWeight(selected.quantity, selected)!, '斤', 'WEIGHT') }}</span>
          </div>
          <dl class="detail-list">
            <template v-if="selected.headCount != null">
              <div><dt>品种</dt><dd>{{ selected.variety }}</dd></div>
              <div><dt>头数</dt><dd>{{ selected.headCount }} 个 / 斤</dd></div>
            </template>
            <div v-else-if="selected.specification"><dt>规格</dt><dd>{{ selected.specification }}</dd></div>
            <div v-if="!isWeightItem(selected) && selected.unitWeight != null"><dt>单件重量</dt><dd>{{ weightText(selected.unitWeight, '斤', 'WEIGHT') }} / {{ selected.unit || '件' }}</dd></div>
            <div><dt>计量方式</dt><dd>{{ isWeightItem(selected) ? '按重量（' + unitLabel + '）' : '按数量（' + (selected.unit || '件') + '）' }}</dd></div>
            <div v-if="selected.unitPrice != null"><dt>单价</dt><dd>{{ unitPriceText(selected.unitPrice, selected.unit, selected.measureType) }}</dd></div>
            <div><dt>SKU 编号</dt><dd>{{ selected.sku }}</dd></div>
          </dl>
          <p v-if="selected.headCount != null" class="muted rack-drawer-note">重量和个数独立维护，出入库时均需填写。</p>
          <div class="rack-drawer-operations">
            <button class="primary" :disabled="!selected.active || !selected.productActive" @click="stockSelected('IN')"><ArrowDownLeft :size="17" />入库</button>
            <button class="secondary" :disabled="!selected.active || selected.quantity <= 0" @click="stockSelected('OUT')"><ArrowUpRight :size="17" />出库</button>
          </div>
        </template>
        <div v-else class="rack-drawer-vacant">
          <Boxes :size="30" />
          <h3>这个{{ storageSlotLabel[slotType(selected)] }}还没有绑定商品</h3>
          <p>{{ admin ? '绑定商品后，即可扫码或选择库位办理出入库。' : '请联系管理员绑定商品。' }}</p>
          <button v-if="admin" class="primary" @click="editSelected">绑定商品</button>
        </div>
        <div class="rack-drawer-links">
          <button v-if="admin && selected.productId" class="secondary" @click="slotAction('unbind')">解绑商品</button>
          <button v-if="admin && !selected.productId && selected.quantity === 0" class="secondary" @click="slotAction('delete')">删除空位</button>
          <button v-if="admin && selected.productId && selected.headCount != null" class="secondary" @click="countSelected">盘点个数</button>
          <button class="secondary" @click="historySelected"><ClipboardList :size="16" />库存流水</button>
          <button v-if="admin" class="secondary" @click="printSelected"><QrCode :size="16" />二维码标签</button>
        </div>
      </div>
    </template>
  </dialog>
</template>

<style scoped>
.rack-board { min-width: 0; }
.rack-board-overview { display: flex; justify-content: space-between; flex-wrap: wrap; align-items: center; gap: 8px 18px; padding: 10px 14px; border-bottom: 1px solid #e8eeea; background: #fbfcfb; }
.rack-board-totals { display: flex; flex-wrap: wrap; align-items: center; gap: 6px 16px; color: #63776c; font-size: 12px; }
.rack-board-totals strong { color: #264c3c; font-size: 14px; font-variant-numeric: tabular-nums; }
.rack-board-weight { border-left: 1px solid #dce6df; padding-left: 16px; display: inline-flex; align-items: baseline; flex-wrap: wrap; gap: 4px; }
.rack-total-sep { color: #9ab0a3; margin: 0 2px; }
.rack-match-count { color: #14785c; }
.rack-board-legend { display: flex; flex-wrap: wrap; gap: 12px; font-size: 11px; color: #6a7b71; }
.rack-board-legend span { display: flex; align-items: center; gap: 5px; }
.rack-board-legend i { display: block; width: 8px; height: 8px; border-radius: 2px; border: 1px solid #c9d6cd; background: #f3f6f4; }
.rack-board-legend i.stocked { background: #208468; border-color: #208468; }
.rack-board-legend i.bound { background: #e4ba6c; border-color: #e4ba6c; }
.rack-board-grid { padding: 14px; display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); align-items: start; gap: 12px; }
.rack-card { min-width: 0; overflow: hidden; border: 1px solid #d8e4dc; border-radius: 10px; background: #fff; }
.rack-card-header { min-width: 0; display: flex; align-items: center; gap: 6px; padding: 6px 10px; min-height: 35px; background: #f5f8f6; border-bottom: 1px solid #e4ece6; }
.rack-card-header h3 { min-width: 0; font-size: 14px; font-weight: 740; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.rack-identity { display: flex; flex-wrap: wrap; align-items: center; gap: 1px 6px; min-width: 0; }
.rack-code { overflow: hidden; text-overflow: ellipsis; color: #6e8074; font-size: 10px; font-family: ui-monospace, monospace; font-variant-numeric: tabular-nums; }
.rack-type-pill { font-size: 10px; padding: 1px 6px; border-radius: 99px; background: #e8f2ec; color: #2b624d; flex-shrink: 0; }
.rack-card-actions { display: flex; align-items: center; gap: 2px; margin-left: auto; }
.rack-card-actions .icon-button { width: 26px; height: 25px; color: #6c8374; border-radius: 5px; }
.rack-card-actions .shelf-delete { color: #ae3d2b; }
.rack-card-actions .shelf-delete:hover { background: #fff0eb; }
.rack-card-layers { display: grid; gap: 5px; padding: 9px 10px; }
.rack-card-layer { min-width: 0; display: grid; grid-template-columns: 22px minmax(0, 1fr); align-items: center; gap: 5px; }
.rack-card-layer.single-layer { grid-template-columns: minmax(0, 1fr); }
.rack-layer-number { color: #6a7e70; font-size: 11px; text-align: left; }
.rack-layer-removed { color: #8c9e93; font-size: 11px; text-align: center; padding: 6px; border: 1px dashed #dde6e0; border-radius: 5px; }
.rack-card-cells { display: grid; gap: 5px; min-width: 0; }
.rack-floor-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(105px, 1fr)); gap: 6px; padding: 9px 10px; }
.rack-floor-cell { flex-direction: column; align-items: stretch; justify-content: space-between; min-height: 54px; padding: 6px 8px; gap: 4px; }
.rack-floor-top { display: flex; align-items: center; justify-content: space-between; gap: 4px; }
.rack-empty-note { grid-column: 1 / -1; color: #84948a; font-size: 12px; text-align: center; padding: 12px 0; }
.rack-cell { display: flex; align-items: center; gap: 5px; min-width: 0; min-height: 34px; padding: 5px 7px; color: #314c3e; background: #f7f9f7; border: 1px solid #e1e8e2; border-radius: 5px; text-align: left; transition: background .12s, border-color .12s; }
.rack-cell:hover { border-color: #71a88d; background: #edf5ef; }
.rack-cell:focus-visible { outline-offset: 1px; }
.rack-cell-index { color: #7b8d80; font-size: 10px; font-variant-numeric: tabular-nums; flex-shrink: 0; }
.rack-cell-empty { flex: 1; text-align: center; color: #5e7565; font-size: 12px; }
.rack-cell.stocked { background: #eaf6ee; border-color: #a9ceba; border-left: 3px solid #208468; padding-left: 5px; }
.rack-cell.bound { background: #fffbf0; border-color: #e9dcbb; }
.rack-cell.not-matched { opacity: .35; }
.rack-cell-name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-size: 12px; font-weight: 650; }
.rack-cell-name small { display: block; font-size: 10px; font-weight: 450; line-height: 1.2; color: #72877a; overflow: hidden; text-overflow: ellipsis; }
.rack-cell-weight { margin-left: auto; white-space: nowrap; font-size: 12px; font-weight: 740; font-variant-numeric: tabular-nums; color: #197058; }
.rack-cell-weight small { font-size: 9px; font-weight: 400; margin-left: 1px; color: #64816f; }
.rack-card-footer { display: flex; align-items: center; flex-wrap: wrap; gap: 6px 10px; padding: 5px 10px; border-top: 1px solid #eef2ef; color: #6b7e70; font-size: 10px; line-height: 1.4; }
.rack-card-footer strong { margin-left: auto; color: #42624f; font-weight: 650; font-size: 11px; font-variant-numeric: tabular-nums; }
.rack-card-footer small { font-size: 10px; font-weight: 400; }
.rack-slot-drawer { position: fixed; inset: 0 0 0 auto; margin: 0; width: min(390px, 100%); max-width: 100%; height: 100dvh; max-height: 100dvh; border-radius: 15px 0 0 15px; border-width: 0 0 0 1px; }
.rack-slot-drawer[open] { display: flex; flex-direction: column; }
.rack-slot-drawer .dialog-head { padding: 20px; }
.rack-drawer-eyebrow { color: #84948a; font-size: 12px; margin-bottom: 7px; }
.rack-slot-drawer h2 { font: 700 21px/1.2 ui-monospace, monospace; }
.rack-drawer-body { flex: 1; min-height: 0; overflow-y: auto; padding: 20px; }
.rack-drawer-location { display: flex; justify-content: space-between; align-items: center; gap: 8px; color: #6c8073; font-size: 12px; }
.rack-drawer-product { font-size: 20px; margin: 28px 0 14px; }
.rack-drawer-stock { display: flex; align-items: baseline; flex-wrap: wrap; gap: 10px; margin-bottom: 24px; color: #6c8274; font-size: 14px; }
.rack-drawer-stock > strong { font-size: 35px; color: #14785c; font-variant-numeric: tabular-nums; }
.rack-drawer-stock small { margin-left: 5px; font-size: 14px; font-weight: 450; }
.rack-drawer-note { font-size: 12px; margin: 14px 0 20px; }
.rack-drawer-operations { display: grid; grid-template-columns: 1fr 1fr; gap: 10px; margin-top: 20px; }
.rack-drawer-links { margin-top: 24px; display: flex; flex-wrap: wrap; gap: 8px; padding-top: 18px; border-top: 1px solid #e6ede8; }
.rack-drawer-links .secondary { font-size: 12px; padding: 7px 9px; }
.rack-drawer-vacant { display: grid; justify-items: center; text-align: center; gap: 12px; padding: 38px 0; color: #7b9383; }
.rack-drawer-vacant h3 { color: #426350; font-size: 16px; }
.rack-drawer-vacant p { font-size: 13px; line-height: 1.7; }
.rack-drawer-vacant .primary { margin-top: 8px; }
@media (max-width: 1200px) {
  .rack-board-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
@media (max-width: 760px) {
  .rack-board-overview { padding: 10px 12px; }
  .rack-board-totals { gap: 6px 12px; }
  .rack-board-legend { gap: 10px; }
  .rack-board-grid { grid-template-columns: minmax(0, 1fr); padding: 10px; gap: 10px; }
  .rack-cell { min-height: 42px; }
  .rack-card-actions .icon-button { width: 32px; height: 32px; }
  .rack-cell-name { font-size: 12px; }
  .rack-cell-name small { font-size: 10px; }
  .rack-cell-index { font-size: 10px; }
}
@media (prefers-reduced-motion: reduce) { .rack-cell { transition: none; } }
</style>
