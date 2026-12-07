<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { X } from 'lucide-vue-next'
import { api, errorMessage } from '../api'
import type { Account, Role, Warehouse } from '../model'
import AppSelect from './AppSelect.vue'

const props = defineProps<{ currentUserId: number }>()
const emit = defineEmits<{ changed: [] }>()
const users = ref<Account[]>([])
const warehouses = ref<Warehouse[]>([])
const error = ref('')
const formError = ref('')
const busy = ref(false)
const action = ref<'edit' | 'delete'>('edit')
const dialog = ref<HTMLDialogElement>()
const statuses = ['待授权', '已启用', '已停用'] as const
type AccountStatus = typeof statuses[number]
const statusOptions = statuses.map(value => ({ value, label: value }))
const form = ref({ username: '', displayName: '', status: '待授权' as AccountStatus, role: 'OPERATOR' as Role, warehouseIds: [] as number[] })
const selected = ref<Account>()
const search = ref('')
const pendingOnly = ref(false)
function accountStatus(user: Account): AccountStatus {
  if (!user.active) return '已停用'
  return user.approved ? '已启用' : '待授权'
}
const needsAccess = (user: Account) => user.active && (!user.approved || !user.warehouseIds.length)
const pendingCount = computed(() => users.value.filter(needsAccess).length)
const rows = computed(() => users.value.filter(user => (!pendingOnly.value || needsAccess(user)) &&
  [user.username, user.displayName, '#' + user.id].some(value => value.toLowerCase().includes(search.value.trim().toLowerCase())))
  .sort((a, b) => Number(needsAccess(b)) - Number(needsAccess(a)) || b.id - a.id))

async function load() {
  try {
    const [accounts, available] = await Promise.all([api<Account[]>('/admin/users'), api<Warehouse[]>('/admin/warehouses')])
    users.value = accounts; warehouses.value = available; error.value = ''
  }
  catch (e) { error.value = errorMessage(e) }
}
function open(user: Account, nextAction: typeof action.value = 'edit') {
  if (busy.value || (nextAction === 'delete' && user.id === props.currentUserId)) return
  selected.value = user
  action.value = nextAction
  formError.value = ''
  form.value = { username: user.username, displayName: user.displayName, role: user.role,
    status: accountStatus(user), warehouseIds: [...user.warehouseIds] }
  dialog.value?.showModal()
}
async function save() {
  if (busy.value || !selected.value) return
  busy.value = true
  formError.value = ''
  try {
    const path = '/admin/users/' + selected.value.id
    if (action.value === 'delete') await api(path, undefined, 'DELETE')
    else {
      const { status, ...details } = form.value
      const active = status !== '已停用'
      await api(path, { ...details, active, approved: active ? status === '已启用' : undefined }, 'PUT')
    }
    dialog.value?.close()
    await load()
    emit('changed')
  } catch (e) { formError.value = errorMessage(e) }
  finally { busy.value = false }
}
onMounted(load)
</script>

<template>
  <section class="panel">
    <div class="toolbar"><h2>仓库账号</h2></div>
    <div class="filter-form"><label class="field">查找用户<input v-model="search" placeholder="姓名、账号编号或账号"></label>
      <label class="check"><input v-model="pendingOnly" type="checkbox"> 仅看待授权或待分配仓库（{{ pendingCount }}）</label>
      <p class="muted">员工使用微信登录后会出现在这里。按姓名或账号编号查找，核对身份并管理角色及仓库访问权限。</p>
    </div>
    <p v-if="error" class="error panel-message" role="alert">{{ error }}</p>
    <div class="table-scroll">
      <table>
        <thead><tr><th>员工姓名 / 账号</th><th>账号编号</th><th>登录方式</th><th>角色</th><th>可访问仓库</th><th>账号状态</th><th>操作</th></tr></thead>
        <tbody><tr v-for="user in rows" :key="user.id"><td>{{ user.displayName }}<small class="code">{{ user.username }}</small></td><td>#{{ user.id }}</td>
          <td>{{ user.wechatBound ? '微信登录' : '历史账号（已停用密码登录）' }}</td>
          <td>{{ user.role === 'ADMIN' ? '管理员' : '仓库操作员' }}</td>
          <td>{{ warehouses.filter(w => user.warehouseIds.includes(w.id)).map(w => w.name + (w.active === false ? '（已归档）' : '')).join('、') || '无' }}</td>
          <td><span :class="['badge', user.active && user.approved ? 'in' : 'neutral']">{{ accountStatus(user) }}</span></td>
          <td><div class="row-actions">
            <button class="text-button" @click="open(user)">{{ needsAccess(user) ? '授权' : '编辑' }}</button>
            <button v-if="user.id !== currentUserId" class="text-button" @click="open(user, 'delete')">删除</button>
          </div></td>
        </tr></tbody>
      </table>
      <p v-if="!rows.length && !error" class="empty">没有符合条件的用户。</p>
    </div>
  </section>
  <dialog ref="dialog" @cancel="event => { if (busy) event.preventDefault() }">
    <div class="dialog-head"><h2>{{ action === 'delete' ? '删除账号' : selected?.wechatBound ? '微信用户授权' : '编辑历史账号' }}</h2>
      <button class="icon-button" aria-label="关闭" :disabled="busy" @click="dialog?.close()"><X :size="20" /></button>
    </div>
    <form v-if="action === 'delete' && selected" class="form-stack dialog-form" @submit.prevent="save">
      <p>确认删除「{{ selected.displayName }}」（#{{ selected.id }}）？删除后该账号将无法登录，之前的操作记录和操作人姓名会保留。</p>
      <p v-if="formError" class="error" role="alert">{{ formError }}</p>
      <div class="dialog-foot">
        <button class="secondary" type="button" :disabled="busy" @click="dialog?.close()">取消</button>
        <button class="primary" :disabled="busy">{{ busy ? '删除中…' : '确认删除' }}</button>
      </div>
    </form>
    <form v-else class="form-stack dialog-form" @submit.prevent="save">
      <fieldset :disabled="busy">
        <label v-if="selected?.wechatBound" class="field">微信账号编号<input :value="'#' + selected.id" readonly><small>用户待授权页显示相同编号。核对身份后授权，仅对当前微信账号生效。</small></label>
        <label class="field">账号<input v-model.trim="form.username" :readonly="selected?.wechatBound" required pattern="[A-Za-z0-9._\-]{2,64}" maxlength="64" autocomplete="off"></label>
        <label class="field">员工姓名<input v-model.trim="form.displayName" required maxlength="100"></label>
        <label class="field">角色<AppSelect v-model="form.role" label="角色" :options="[{ value: 'OPERATOR', label: '仓库操作员' }, { value: 'ADMIN', label: '管理员' }] as const" /></label>
        <label class="field">账号状态<AppSelect v-model="form.status" label="账号状态" :options="statusOptions" :disabled="selected?.id === currentUserId" /></label>
        <div class="field"><span>可访问仓库</span>
          <label v-for="warehouse in warehouses.filter(w => w.active !== false || form.warehouseIds.includes(w.id))" :key="warehouse.id" class="check">
            <input v-model="form.warehouseIds" type="checkbox" :value="warehouse.id"> {{ warehouse.name }}{{ warehouse.active === false ? '（已归档）' : '' }}
          </label>
          <small>账号启用后，员工只能访问勾选的仓库。留空表示无仓库权限。</small>
        </div>
      </fieldset>
      <p v-if="formError" class="error" role="alert">{{ formError }}</p>
      <div class="dialog-foot"><button class="primary" :disabled="busy">{{ busy ? '保存中…' : selected?.wechatBound ? '保存授权' : '保存账号' }}</button></div>
    </form>
  </dialog>
</template>
