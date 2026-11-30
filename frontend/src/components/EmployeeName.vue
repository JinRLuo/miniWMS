<script setup lang="ts">
import { ref, watch } from 'vue'
import { api, errorMessage } from '../api'
import type { Account } from '../model'

const props = defineProps<{ account: Account; firstTime?: boolean }>()
const emit = defineEmits<{ saved: [account: Account] }>()
const name = ref('')
const busy = ref(false)
const error = ref('')
const saved = ref(false)
watch(() => props.account.displayName, value => {
  name.value = props.firstTime && /^微信用户\d*$/.test(value) ? '' : value
}, { immediate: true })
watch(name, () => { saved.value = false })
async function save() {
  if (busy.value) return
  error.value = ''; saved.value = false
  const displayName = name.value.trim()
  if (!displayName || displayName.length > 100) { error.value = '请填写员工姓名，最多 100 个字符'; return }
  busy.value = true
  try {
    const account = await api<Account>('/auth/profile', { displayName }, 'PUT')
    name.value = account.displayName
    emit('saved', account)
    saved.value = true
  } catch (e) { error.value = errorMessage(e) }
  finally { busy.value = false }
}
</script>

<template>
  <form class="form-stack employee-name-form" @submit.prevent="save">
    <label class="field">员工姓名（昵称）<input v-model="name" required maxlength="100" autocomplete="name" placeholder="请输入员工姓名" :disabled="busy"></label>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <div class="preferences-actions">
      <span v-if="saved" class="preferences-saved" role="status">员工姓名已保存</span>
      <button class="primary" :disabled="busy">{{ busy ? '保存中…' : firstTime ? '保存并进入仓库' : '保存员工姓名' }}</button>
    </div>
  </form>
</template>
