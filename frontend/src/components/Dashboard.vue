<script setup lang="ts">
import { computed, onActivated, ref, watch } from 'vue'
import { Archive, ArrowDownLeft, ArrowRight, ArrowUpRight, ArrowLeftRight, Boxes, ScanLine, TriangleAlert } from 'lucide-vue-next'
import { api, errorMessage, params } from '../api'
import { dateTime, decimal, typeLabel, warehouseSlotLabel, type ProductStats, type Movement, type Page, type Summary, type Trend, type Warehouse } from '../model'
import TrendChart from './TrendChart.vue'
import AppSelect from './AppSelect.vue'
import { useWeight } from '../weight'
import { showTransfers } from '../features'

const props = defineProps<{ summary?: Summary; restricted: boolean; today: string; zone: string; mobile: boolean; warehouse: Warehouse }>()
const { weightText, displayUnit } = useWeight()
const quickActions = [
  { key: 'IN', label: '商品入库', icon: ArrowDownLeft },
  { key: 'OUT', label: '商品出库', icon: ArrowUpRight },
  { key: 'TRANSFER', label: '库位移库', icon: ArrowLeftRight },
] as const
defineEmits<{ navigate: [page: string]; lowStock: []; action: [type: 'IN' | 'OUT' | 'TRANSFER'] }>()
const recent = ref<Movement[]>([])
const recentError = ref('')
const error = ref('')
const days = ref(7)
const unit = ref('')
watch(() => props.summary?.units, units => {
  if (!units?.some(row => row.unit === unit.value)) unit.value = units?.[0]?.unit || ''
}, { immediate: true })
const current = computed(() => props.summary?.units.find(row => row.unit === unit.value))
const slotLabel = computed(() => warehouseSlotLabel(props.warehouse))
const amount = (value: number) => weightText(value, unit.value, current.value?.measureType).trim()
const metrics = computed(() => [
  { label: '当前总库存', value: amount(current.value?.quantity ?? 0), icon: Archive, color: 'green' },
  { label: '今日入库', value: amount(current.value?.inbound ?? 0), icon: ArrowDownLeft, color: 'green' },
  { label: '今日出库', value: amount(current.value?.outbound ?? 0), icon: ArrowUpRight, color: 'sand' },
  { label: props.warehouse.type === 'FISH_MAW' ? '启用规格' : '启用商品', value: String(props.summary?.products ?? 0), icon: Boxes, color: 'blue' },
])
const range = computed(() => {
  const start = new Date(props.today + 'T00:00:00Z')
  start.setUTCDate(start.getUTCDate() - days.value + 1)
  return { from: start.toISOString().slice(0, 10), to: props.today }
})
const report = ref<{ trend: Trend[]; ranked: ProductStats[] }>()
const totals = computed(() => {
  const rows = report.value?.trend || []
  const inbound = decimal(rows.reduce((sum, row) => sum + row.inbound, 0))
  const outbound = decimal(rows.reduce((sum, row) => sum + row.outbound, 0))
  const net = decimal(inbound - outbound)
  return [['入库合计', amount(inbound)], ['出库合计', amount(outbound)], ['净入库', (net > 0 ? '+' : '') + amount(net)]]
})
let reportVersion = 0
async function loadReport() {
  const version = ++reportVersion
  if (props.restricted || !unit.value) return
  const selected = unit.value
  error.value = ''
  try {
    const [trend, products] = await Promise.all([
      api<Trend[]>('/reports/trend' + params({ ...range.value, unit: selected })),
      api<ProductStats[]>('/reports/products' + params(range.value)),
    ])
    if (version !== reportVersion) return
    const unified = products.some(row => row.dashboardOutbound !== undefined)
    const ranked = products
      .filter(row => unified ? (row.dashboardOutbound ?? 0) > 0 : row.unit === selected && row.outbound > 0)
      .sort((a, b) => (unified ? (b.dashboardOutbound ?? 0) - (a.dashboardOutbound ?? 0) : b.outbound - a.outbound) || a.id - b.id)
      .slice(0, 5)
    report.value = { trend, ranked }
  } catch (e) { if (version === reportVersion) error.value = errorMessage(e) }
}
watch([unit, range], () => { report.value = undefined; void loadReport() })
let recentVersion = 0
onActivated(async () => {
  void loadReport()
  const version = ++recentVersion
  recentError.value = ''
  try {
    const history = await api<Page<Movement>>('/stock/movements' + (props.restricted ? '?mine=true' : ''))
    if (version === recentVersion) recent.value = history.rows.slice(0, 6)
  } catch (e) { if (version === recentVersion) recentError.value = errorMessage(e) }
})
</script>

<template>
  <section class="panel dashboard-actions">
    <div><h2>{{ restricted ? '仓库操作' : '今日仓储概览' }}</h2>
      <p>{{ today }}<template v-if="summary"> · 已用库位 {{ summary.occupiedSlots }} / {{ summary.slots }}</template></p>
    </div>
    <button v-if="summary" class="stock-alert" :class="{ warning: summary.lowStock }" @click="$emit('lowStock')">
      <TriangleAlert :size="16" />低库存 {{ summary.lowStock }} 种<ArrowRight :size="15" />
    </button>
    <AppSelect v-if="summary && summary.units.length > 1" v-model="unit" class="unit-select" label="概览和报表计量单位" :options="summary.units.map(u => ({ value: u.unit, label: displayUnit(u.unit, undefined, u.measureType) }))" />
    <div class="toolbar-end">
      <button v-for="item in quickActions.filter(item => (showTransfers && !restricted) || item.key !== 'TRANSFER')"
        :key="item.key" :class="item.key === 'IN' ? 'primary' : 'secondary'" @click="$emit('action', item.key)">
        <component :is="mobile && item.key === 'IN' ? ScanLine : item.icon" :size="17" />{{ mobile && item.key === 'IN' ? '扫码入库' : item.label }}
      </button>
    </div>
  </section>
  <div v-if="!restricted && summary" class="metrics">
    <article v-for="metric in metrics" :key="metric.label" class="panel metric">
      <span :class="['metric-icon', metric.color]"><component :is="metric.icon" :size="19" /></span>
      <span>{{ metric.label }}</span><strong>{{ metric.value }}</strong>
    </article>
  </div>
  <div v-if="!restricted && summary" class="dashboard-grid">
    <section class="panel">
      <div class="panel-head report-heading">
        <div><h2>出入库趋势</h2><p>{{ range.from }} 至 {{ range.to }} · 按仓库时区</p></div>
        <div class="tabs compact" aria-label="报表周期">
          <button v-for="n in [7, 30]" :key="n" :class="{ selected: days === n }" :aria-pressed="days === n" @click="days = n">近 {{ n }} 天</button>
        </div>
      </div>
      <p v-if="error" class="error panel-message" role="alert">{{ error }} <button class="text-button" @click="loadReport">重试</button></p>
      <template v-if="report">
        <div class="flow-totals"><div v-for="[label, value] in totals" :key="label"><small>{{ label }}</small><strong>{{ value }}</strong></div></div>
        <div class="legend dashboard-legend"><span>入库</span><span>出库</span></div>
        <TrendChart :data="report.trend" :unit="unit" />
      </template>
      <p v-else-if="!error" class="empty">{{ unit ? '正在读取报表…' : '暂无库存数据' }}</p>
    </section>
    <section class="panel">
      <div class="panel-head"><div><h2>出库前五</h2><p>近 {{ days }} 天 · {{ displayUnit(unit) }}</p></div>
        <button v-if="!mobile" class="text-button" @click="$emit('navigate', 'reports')">完整报表 <ArrowRight :size="15" /></button>
      </div>
      <div v-if="report?.ranked.length" class="dashboard-rank">
        <div class="rank-header"><span>{{ warehouse.type === 'FISH_MAW' ? '规格' : '商品' }}</span><span>出库量</span><span>当前库存</span></div>
        <div v-for="row in report.ranked" :key="row.id" class="rank-row">
          <span>{{ row.name }}</span><strong>{{ amount(row.dashboardOutbound ?? row.outbound) }}</strong><span>{{ amount(row.dashboardQuantity ?? row.quantity) }}</span>
          <div class="rank-track" aria-hidden="true"><i :style="{ width: 100 * (row.dashboardOutbound ?? row.outbound) / Math.max(1e-9, report.ranked[0].dashboardOutbound ?? report.ranked[0].outbound) + '%' }"></i></div>
        </div>
      </div>
      <p v-else class="empty">{{ error ? '报表读取失败' : report || !unit ? '这段时间没有出库记录' : '正在读取报表…' }}</p>
    </section>
  </div>
  <p v-if="recentError" class="error" role="alert">{{ recentError }}</p>
  <section class="panel">
    <div class="panel-head">
      <div><h2>{{ restricted ? '我的最近操作' : '最近操作' }}</h2><p>{{ restricted ? '近 7 天本人操作的出入库记录。' : '近 7 天所有人的最近出入库操作。' }}</p></div><button class="text-button" @click="$emit('navigate', 'history')">查看记录 <ArrowRight :size="16" /></button>
    </div>
    <div class="table-scroll">
      <table v-if="recent.length" role="table">
        <thead role="rowgroup"><tr role="row"><th scope="col">操作</th><th scope="col">商品</th><th scope="col">{{ slotLabel }}</th><th scope="col">数量</th><th scope="col">操作人</th><th scope="col">时间</th></tr></thead>
        <tbody role="rowgroup"><tr v-for="row in recent" :key="row.id" role="row">
          <td role="cell"><span :class="['badge', row.type.toLowerCase()]">{{ typeLabel[row.type] }}</span></td>
          <td role="cell" data-label="商品">{{ row.product }}<small>{{ row.sku }}</small></td>
          <td role="cell" :data-label="slotLabel" class="code">{{ row.slot }}</td>
          <td role="cell" data-label="数量">{{ row.afterQty > row.beforeQty ? '+' : '−' }}{{ weightText(row.quantity, row.unit, row.measureType) }}</td>
          <td role="cell" data-label="操作人">{{ row.operator }}</td>
          <td role="cell" data-label="时间">{{ dateTime(row.createdAt, zone) }}</td>
        </tr></tbody>
      </table>
      <p v-else class="empty">近 7 天暂无库存操作。</p>
    </div>
  </section>
</template>
