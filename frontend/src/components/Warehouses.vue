<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { Plus, X } from 'lucide-vue-next'
import { api, errorMessage } from '../api'
import AppSelect from './AppSelect.vue'
import {
  dashboardUnitLabel, dashboardUnitOptions, storageTypeLabel, storageTypeOptions,
  warehouseDashboardUnit, warehouseStorageType,
  type Account, type DashboardUnit, type StorageType, type Warehouse,
} from '../model'

const props = defineProps<{ currentUserId: number; currentWarehouseId: number }>()
const emit = defineEmits<{ changed: []; enter: [id: number] }>()

const warehouses = ref<Warehouse[]>([])
const users = ref<Account[]>([])
const error = ref('')
const formError = ref('')
const busy = ref(false)
const dialog = ref<HTMLDialogElement>()
const editId = ref<number | null>(null)
const form = ref({
  name: '',
  type: 'GENERAL' as 'GENERAL' | 'FISH_MAW',
  defaultStorageType: 'FLOOR_STACK' as StorageType,
  dashboardUnit: 'WEIGHT' as DashboardUnit,
  active: true,
  userIds: [] as number[],
})

const presets: { title: string; subtitle: string; type: 'GENERAL' | 'FISH_MAW'; defaultStorageType: StorageType; dashboardUnit: DashboardUnit }[] = [
  { title: '地堆/半成品仓', subtitle: '默认地堆位 · 工作台统一按重量汇总', type: 'GENERAL', defaultStorageType: 'FLOOR_STACK', dashboardUnit: 'WEIGHT' },
  { title: '隔板货架仓', subtitle: '默认隔板货架位 · 工作台按重量汇总', type: 'GENERAL', defaultStorageType: 'SHELF_LAYER', dashboardUnit: 'WEIGHT' },
  { title: '托盘仓', subtitle: '默认托盘位 · 工作台按重量汇总', type: 'GENERAL', defaultStorageType: 'PALLET', dashboardUnit: 'WEIGHT' },
  { title: '纯计件/包材仓', subtitle: '工作台按件数汇总 · 无需填单件重量', type: 'GENERAL', defaultStorageType: 'SHELF_LAYER', dashboardUnit: 'COUNT' },
  { title: '鱼胶专仓', subtitle: '格口货架位 · 品种头数与双计量个数', type: 'FISH_MAW', defaultStorageType: 'GRID_RACK', dashboardUnit: 'WEIGHT' },
]

const typeOptions = [
  { value: 'GENERAL', label: '通用仓库（支持按数量与按重量混合）' },
  { value: 'FISH_MAW', label: '鱼胶专仓（品种、头数、重量+个数双计量）' },
] as const

async function load() {
  try {
    const [list, accounts] = await Promise.all([api<Warehouse[]>('/admin/warehouses'), api<Account[]>('/admin/users')])
    warehouses.value = list
    users.value = accounts.filter(u => u.active && u.approved)
    error.value = ''
  } catch (e) {
    error.value = errorMessage(e)
  }
}

function open(warehouse?: Warehouse) {
  if (busy.value) return
  formError.value = ''
  editId.value = warehouse?.id ?? null
  form.value = warehouse
    ? {
        name: warehouse.name,
        type: warehouse.type,
        defaultStorageType: warehouseStorageType(warehouse),
        dashboardUnit: warehouseDashboardUnit(warehouse),
        active: warehouse.active !== false,
        userIds: [],
      }
    : {
        name: '',
        type: 'GENERAL',
        defaultStorageType: 'FLOOR_STACK',
        dashboardUnit: 'WEIGHT',
        active: true,
        userIds: [props.currentUserId],
      }
  dialog.value?.showModal()
}

function applyPreset(preset: typeof presets[number]) {
  form.value.type = preset.type
  form.value.defaultStorageType = preset.defaultStorageType
  form.value.dashboardUnit = preset.dashboardUnit
}

async function save() {
  if (busy.value) return
  busy.value = true
  formError.value = ''
  try {
    const dashboardUnit: DashboardUnit = form.value.type === 'FISH_MAW' ? 'WEIGHT' : form.value.dashboardUnit
    const body = editId.value
      ? { name: form.value.name, type: form.value.type, defaultStorageType: form.value.defaultStorageType, dashboardUnit, active: form.value.active }
      : { name: form.value.name, type: form.value.type, defaultStorageType: form.value.defaultStorageType, dashboardUnit, active: true, userIds: form.value.userIds }
    await api<Warehouse>('/admin/warehouses' + (editId.value ? '/' + editId.value : ''), body, editId.value ? 'PUT' : 'POST')
    dialog.value?.close()
    await load()
    emit('changed')
  } catch (e) {
    formError.value = errorMessage(e)
  } finally {
    busy.value = false
  }
}

onMounted(load)
</script>

<template>
  <section class="panel">
    <div class="toolbar">
      <div>
        <h2>仓库列表</h2>
        <p class="muted">可按业务场景新增自定义仓库。仓内新建货架或堆放区时，默认沿用仓库类型，也支持自由混用 4 种库位类型。</p>
      </div>
      <div class="toolbar-end">
        <button class="primary" @click="open()"><Plus :size="17" /> 新增仓库</button>
      </div>
    </div>
    <p v-if="error" class="error panel-message" role="alert">{{ error }}</p>
    <div class="table-scroll">
      <table v-if="warehouses.length" role="table">
        <thead>
          <tr>
            <th>仓库名称</th>
            <th>业务模式</th>
            <th>工作台单位</th>
            <th>默认库位类型</th>
            <th>状态</th>
            <th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="w in warehouses" :key="w.id">
            <td><strong>{{ w.name }}</strong><small class="code">仓库 #{{ w.id }}</small></td>
            <td>{{ w.type === 'FISH_MAW' ? '鱼胶专仓（双计量）' : '通用仓库' }}</td>
            <td>{{ dashboardUnitLabel[warehouseDashboardUnit(w)] }}</td>
            <td>{{ storageTypeLabel[warehouseStorageType(w)] }}</td>
            <td><span :class="['badge', w.active !== false ? 'in' : 'neutral']">{{ w.active !== false ? '启用' : '已归档' }}</span></td>
            <td>
              <div class="row-actions">
                <button v-if="w.active !== false && w.id !== currentWarehouseId" class="text-button" @click="emit('enter', w.id)">切换进入</button>
                <button class="text-button" @click="open(w)">编辑</button>
              </div>
            </td>
          </tr>
        </tbody>
      </table>
      <p v-else-if="!error" class="empty">暂无仓库。</p>
    </div>
  </section>

  <dialog ref="dialog" @cancel="event => { if (busy) event.preventDefault() }">
    <div class="dialog-head">
      <h2>{{ editId ? '编辑仓库' : '新增仓库' }}</h2>
      <button class="icon-button" aria-label="关闭" :disabled="busy" @click="dialog?.close()"><X :size="20" /></button>
    </div>
    <form class="form-stack dialog-form" @submit.prevent="save">
      <fieldset :disabled="busy">
        <div v-if="!editId" class="field">
          <span>快捷场景模板</span>
          <div class="preset-grid">
            <button v-for="preset in presets" :key="preset.title" type="button"
              :class="['preset-card', { selected: form.type === preset.type && form.defaultStorageType === preset.defaultStorageType && form.dashboardUnit === preset.dashboardUnit }]"
              @click="applyPreset(preset)">
              <strong>{{ preset.title }}</strong>
              <small>{{ preset.subtitle }}</small>
            </button>
          </div>
        </div>
        <label class="field">仓库名称<input v-model.trim="form.name" required maxlength="100" placeholder="例如：干货仓库"></label>
        <label class="field">业务模板
          <AppSelect v-model="form.type" label="业务模板" :disabled="!!editId" :options="typeOptions" />
          <small v-if="editId">已建仓库的业务模板固定，不可更改。</small>
        </label>
        <label class="field">工作台统计单位
          <AppSelect v-model="form.dashboardUnit" label="工作台统计单位" :disabled="form.type === 'FISH_MAW'" :options="dashboardUnitOptions" />
          <small>{{ form.dashboardUnit === 'WEIGHT' ? '工作台与报表统一折算为重量展示，添加按数量商品时须填写单件重量。' : '工作台直接按件数汇总，仓内仅使用按数量商品，不强制填单件重量。' }}</small>
        </label>
        <label class="field">默认货架 / 库位类型
          <AppSelect v-model="form.defaultStorageType" label="默认货架类型" :options="storageTypeOptions" />
          <small>仅作为仓内新建货架或堆放区时的默认选项，仍可随时在同仓内混用其他类型。</small>
        </label>
        <div v-if="!editId && users.length" class="field">
          <span>初始授权员工</span>
          <label v-for="account in users" :key="account.id" class="check">
            <input v-model="form.userIds" type="checkbox" :value="account.id" :disabled="account.id === currentUserId">
            {{ account.displayName }}（#{{ account.id }}{{ account.id === currentUserId ? '，当前管理员自动授权' : '' }}）
          </label>
          <small>创建后也可随时在「账号管理」调整各员工的可访问仓库。</small>
        </div>
        <label v-if="editId" class="check">
          <input v-model="form.active" type="checkbox"> 启用此仓库（取消勾选即停用归档，需先清空全部库存）
        </label>
      </fieldset>
      <p v-if="formError" class="error" role="alert">{{ formError }}</p>
      <div class="dialog-foot">
        <button type="button" class="secondary" :disabled="busy" @click="dialog?.close()">取消</button>
        <button class="primary" :disabled="busy">{{ busy ? '保存中…' : editId ? '保存修改' : '创建仓库' }}</button>
      </div>
    </form>
  </dialog>
</template>
