<script setup lang="ts">
import { ref, watch } from 'vue'
import { Check, Scale, UserRound } from 'lucide-vue-next'
import { api, errorMessage } from '../api'
import type { Preferences, WeightUnit } from '../weight'
import type { Account } from '../model'
import EmployeeName from './EmployeeName.vue'

const props = defineProps<{ preferences: Preferences; account: Account }>()
const emit = defineEmits<{ saved: [preferences: Preferences]; accountSaved: [account: Account] }>()
const unit = ref<WeightUnit>(props.preferences.weightUnit)
const busy = ref(false)
const error = ref('')
const saved = ref(false)
watch(() => props.preferences.weightUnit, value => { unit.value = value })
watch(unit, () => { saved.value = false })
async function save() {
  if (busy.value) return
  busy.value = true; error.value = ''; saved.value = false
  try {
    const result = await api<Preferences>('/auth/preferences', { weightUnit: unit.value }, 'PUT')
    emit('saved', result)
    saved.value = true
  } catch (e) { error.value = errorMessage(e) }
  finally { busy.value = false }
}
</script>

<template>
  <section class="panel preferences-panel">
    <div class="panel-head"><div><h2>重量单位</h2><p>仅对当前账号生效，电脑和手机共用你的设置。</p></div><Scale :size="23" /></div>
    <form @submit.prevent="save">
      <fieldset :disabled="busy" class="weight-options">
        <label v-for="choice in [{ value: 'JIN', title: '斤', description: '默认单位' }, { value: 'GRAM', title: '克/千克', description: '1 斤 = 500 克' }] as const"
          :key="choice.value" :class="['weight-option', { selected: unit === choice.value }]">
          <input v-model="unit" type="radio" name="weight-unit" :value="choice.value"><span><strong>{{ choice.title }}</strong><small>{{ choice.description }}</small></span>
        </label>
      </fieldset>
      <p class="preferences-note">所有按重量计量的商品（如鱼胶、干货称重品）的库存、出入库、报表和 CSV 导出都会使用所选单位。满 1000g 自动显示为 kg，输入时可切换克或千克，默认克，最小精度为 0.5g。头数仍表示每斤的个数。</p>
      <p v-if="error" class="error" role="alert">{{ error }}</p>
      <div class="preferences-actions"><span v-if="saved" class="preferences-saved" role="status"><Check :size="17" />已保存，仅对当前账号生效</span>
        <button class="primary" :disabled="busy">{{ busy ? '保存中…' : '保存设置' }}</button></div>
    </form>
  </section>
  <section class="panel preferences-panel">
    <div class="panel-head"><div><h2>员工姓名</h2><p>作为昵称及出入库操作人姓名，网页和小程序同步使用。</p></div><UserRound :size="23" /></div>
    <EmployeeName :account="account" @saved="emit('accountSaved', $event)" />
  </section>
  <section class="panel preferences-panel">
    <div class="panel-head"><div><h2>微信账号</h2><p>账号 #{{ account.id }}</p></div></div>
    <div class="preferences-body"><p class="preferences-note">网页和小程序共用此微信账号、角色与个人设置。网页登录时，使用微信扫一扫并在小程序中确认即可。</p></div>
  </section>
</template>
