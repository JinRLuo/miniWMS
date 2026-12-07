export type StorageType = 'SHELF_LAYER' | 'GRID_RACK' | 'FLOOR_STACK' | 'PALLET'
export type MeasureType = 'COUNT' | 'WEIGHT'
export type DashboardUnit = 'WEIGHT' | 'COUNT'

export interface Warehouse {
  id: number
  name: string
  type: 'GENERAL' | 'FISH_MAW'
  defaultStorageType?: StorageType
  dashboardUnit?: DashboardUnit
  active?: boolean
}

export const dashboardUnitLabel: Record<DashboardUnit, string> = {
  WEIGHT: '重量',
  COUNT: '件数',
}

export const dashboardUnitOptions: { value: DashboardUnit; label: string; description: string }[] = [
  { value: 'WEIGHT', label: '按重量统一汇总（默认）', description: '工作台按重量汇总；按数量商品需填单件重量自动换算' },
  { value: 'COUNT', label: '按件数统一汇总', description: '工作台直接按件数相加，不强制填单件重量' },
]

export function warehouseDashboardUnit(warehouse?: Pick<Warehouse, 'type' | 'dashboardUnit'> | null): DashboardUnit {
  if (warehouse?.dashboardUnit) return warehouse.dashboardUnit
  return warehouse?.type === 'FISH_MAW' ? 'WEIGHT' : 'COUNT'
}

export function convertedWeight(quantity: number, item?: { measureType?: MeasureType | null; unitWeight?: number | null } | null) {
  if (!item || item.measureType === 'WEIGHT' || item.unitWeight == null) return null
  return decimal(quantity * item.unitWeight)
}

export const storageTypeLabel: Record<StorageType, string> = {
  FLOOR_STACK: '地堆位',
  PALLET: '托盘位',
  SHELF_LAYER: '隔板货架位',
  GRID_RACK: '格口货架位',
}

export const storageSlotLabel: Record<StorageType, string> = {
  FLOOR_STACK: '地堆位',
  PALLET: '托盘位',
  SHELF_LAYER: '货架层',
  GRID_RACK: '格子',
}

export const storageTypeOptions: { value: StorageType; label: string; description: string }[] = [
  { value: 'FLOOR_STACK', label: '地堆位', description: '平面按区域划分堆位，同规格集中堆放' },
  { value: 'PALLET', label: '托盘位', description: '支持单层或多层托盘区，按层和位编号' },
  { value: 'SHELF_LAYER', label: '隔板货架位', description: '多层货架，每层 1 个库位（如零食仓）' },
  { value: 'GRID_RACK', label: '格口货架位', description: '多层货架，每层可配多个格子（如鱼胶仓）' },
]

export const commonCountUnits = ['瓶', '盒', '箱', '袋', '件', '包', '桶'] as const

export function warehouseStorageType(warehouse?: Pick<Warehouse, 'type' | 'defaultStorageType'> | null): StorageType {
  if (warehouse?.defaultStorageType) return warehouse.defaultStorageType
  return warehouse?.type === 'FISH_MAW' ? 'GRID_RACK' : 'SHELF_LAYER'
}

export function warehouseSlotLabel(warehouse?: Pick<Warehouse, 'type' | 'defaultStorageType'> | null) {
  return storageSlotLabel[warehouseStorageType(warehouse)]
}

export function isWeightItem(item?: { measureType?: MeasureType | null; unit?: string | null; headCount?: number | null } | null) {
  if (!item) return false
  if (item.measureType) return item.measureType === 'WEIGHT'
  return item.headCount != null || item.unit === '斤'
}

export function historyRange(today: string) {
  const start = new Date(Date.parse(today + 'T00:00:00Z') - 7 * 86400000)
  return { from: start.toISOString().slice(0, 10), to: today }
}

export type Role = 'ADMIN' | 'OPERATOR'
export type Type = 'IN' | 'OUT' | 'TRANSFER_OUT' | 'TRANSFER_IN'

export interface Account {
  id: number
  username: string
  displayName: string
  role: Role
  active: boolean
  approved: boolean
  phone: string | null
  wechatBound: boolean
  employeeNameSet: boolean
  warehouseIds: number[]
}
export interface Product {
  id: number
  sku: string
  name: string
  barcode: string | null
  category: string | null
  specification: string | null
  unit: string
  measureType?: MeasureType
  unitWeight?: number | null
  imageUrl: string | null
  warningLevel: number | null
  active: boolean
  note: string | null
  quantity: number
  warehouseId: number
  variety: string | null
  headCount: number | null
  pieceCount: number | null
  specificationLocked: boolean
  unitPrice: number | null
}
export interface Shelf {
  id: number
  code: string
  name: string
  layerCount: number
  warehouseId: number
  storageType?: StorageType
}
export interface Slot {
  id: number
  shelfId: number
  shelfCode: string
  storageType?: StorageType
  code: string
  layerNo: number
  productId: number | null
  sku: string | null
  productName: string | null
  unit: string | null
  measureType?: MeasureType | null
  unitWeight?: number | null
  specification: string | null
  quantity: number
  active: boolean
  productActive: boolean
  unitPrice: number | null
  warehouseId: number
  cellNo: number
  variety: string | null
  headCount: number | null
  pieceCount: number | null
}
export type ProductChoice = Pick<Product, 'id' | 'sku' | 'name' | 'active' | 'variety' | 'headCount' | 'measureType' | 'unit'> & { deleted?: boolean }
export type SlotChoice = Pick<Slot, 'id' | 'code' | 'active'>
export interface OperatorChoice { id: number; displayName: string; active: boolean; deleted: boolean }
export interface StockWorkspace {
  locations: Slot[]
  historyProducts: ProductChoice[]
  historySlots: SlotChoice[]
  historyOperators: OperatorChoice[]
  zone: string
  today: string
}
export interface Summary {
  products: number
  occupiedSlots: number
  slots: number
  lowStock: number
  units: { unit: string; measureType?: MeasureType; quantity: number; inbound: number; outbound: number }[]
  zone: string
  today: string
}
export interface Movement {
  id: number
  createdAt: number
  type: Type
  documentNo: string
  sku: string
  product: string
  slot: string
  quantity: number
  beforeQty: number
  afterQty: number
  pieceCount: number | null
  beforePieces: number | null
  afterPieces: number | null
  operator: string
  note: string | null
  unit: string
  measureType?: MeasureType
  headCount?: number | null
}
export interface Transfer {
  pieceCount: number | null
  id: number
  createdAt: number
  transferNo: string
  sku: string
  product: string
  source: string
  target: string
  quantity: number
  operator: string
  note: string | null
  unit: string
  measureType?: MeasureType
  headCount?: number | null
}
export interface Page<T> { rows: T[]; more: boolean }
export interface Trend { date: string; inbound: number; outbound: number }
export interface ProductStats {
  inboundPieces: number | null
  outboundPieces: number | null
  pieceCount: number | null
  id: number
  sku: string
  name: string
  unit: string
  measureType?: MeasureType
  unitWeight?: number | null
  inbound: number
  outbound: number
  quantity: number
  dashboardInbound?: number
  dashboardOutbound?: number
  dashboardQuantity?: number
}
export interface StockResult {
  documentNo: string
  changes: { slotId: number; type: Type; beforeQty: number; afterQty: number; beforePieces: number | null; afterPieces: number | null }[]
}
export const typeLabel: Record<Type, string> = {
  IN: '入库', OUT: '出库', TRANSFER_IN: '移库转入', TRANSFER_OUT: '移库转出',
}

export const pieceText = (value: number | null | undefined, unknown = '个数待盘点') => value == null ? unknown : number(value) + ' 个'
export const decimal = (value: number) => Math.round(value * 1000) / 1000

export const number = (value: number) => new Intl.NumberFormat('zh-CN').format(value)
export const includes = (query: string, ...values: (string | null | undefined)[]) =>
  values.some(value => value?.toLowerCase().includes(query.trim().toLowerCase()))

export function dateTime(value: number, zone: string) {
  return new Intl.DateTimeFormat('zh-CN', {
    timeZone: zone, month: '2-digit', day: '2-digit', year: 'numeric',
    hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false,
  }).format(value)
}

export function requestId() {
  // getRandomValues is also available on the PC development server over HTTP.
  const bytes = crypto.getRandomValues(new Uint8Array(16))
  bytes[6] = (bytes[6] & 15) | 64
  bytes[8] = (bytes[8] & 63) | 128
  const hex = [...bytes].map(b => b.toString(16).padStart(2, '0')).join('')
  return [hex.slice(0, 8), hex.slice(8, 12), hex.slice(12, 16), hex.slice(16, 20), hex.slice(20)].join('-')
}
