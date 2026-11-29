<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { ScanLine } from 'lucide-vue-next'
import { api, errorMessage } from '../api'
import type { Account } from '../model'

const emit = defineEmits<{ signedIn: [account: Account] }>()
const image = ref('')
const verificationCode = ref('')
const busy = ref(false)
const error = ref('')
const message = ref('')
let expiresAt = 0
let generation = 0
let timer: ReturnType<typeof setTimeout> | undefined

async function recoverSession(version: number) {
  try {
    const account = await api<Account>('/auth/me')
    if (version === generation) emit('signedIn', account)
    return true
  } catch { return false }
}

async function start() {
  const version = ++generation
  clearTimeout(timer)
  busy.value = true; error.value = ''; message.value = ''; image.value = ''
  try {
    const result = await api<{ image: string; verificationCode: string; expiresAt: number }>('/auth/wechat/web/start', {})
    if (version !== generation) return
    image.value = result.image; verificationCode.value = result.verificationCode; expiresAt = result.expiresAt
    message.value = '请用微信扫一扫，在手机上核对验证码并确认登录'
    timer = setTimeout(() => poll(version), 1500)
  } catch (e) { if (version === generation && !await recoverSession(version)) error.value = errorMessage(e) }
  finally { if (version === generation) busy.value = false }
}

async function poll(version: number) {
  if (version !== generation) return
  if (Date.now() >= expiresAt) { image.value = ''; message.value = '登录码已过期，请刷新后重新扫码'; return }
  try {
    const result = await api<{ state: string }>('/auth/wechat/web/status')
    if (version !== generation) return
    if (result.state === 'CONFIRMED') {
      busy.value = true; message.value = '已确认，正在登录…'
      const account = await api<Account>('/auth/wechat/web/complete', {})
      if (version === generation) emit('signedIn', account)
      return
    }
    if (result.state !== 'WAITING') {
      image.value = ''; message.value = result.state === 'CANCELLED' ? '登录已取消，请刷新后重新扫码' : '登录码已失效，请重新生成'
      return
    }
    timer = setTimeout(() => poll(version), 1500)
  } catch (e) {
    if (version === generation && await recoverSession(version)) return
    if (version === generation) { error.value = errorMessage(e); image.value = '' }
  } finally { if (version === generation) busy.value = false }
}

onMounted(start)
onBeforeUnmount(() => { generation++; clearTimeout(timer) })
</script>

<template>
  <div class="wechat-login">
    <div class="wechat-code" :aria-busy="busy">
      <img v-if="image" :src="image" alt="请使用微信扫一扫登录仓库">
      <div v-else class="wechat-code-placeholder"><ScanLine :size="42" /><span>{{ busy ? '正在生成登录码…' : '请重新生成登录码' }}</span></div>
    </div>
    <p v-if="image" class="wechat-verification">核对码 <strong>{{ verificationCode }}</strong></p>
    <p v-if="message" class="muted" role="status">{{ message }}</p>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <button type="button" class="text-button" :disabled="busy" @click="start">{{ image ? '刷新登录码' : '重新生成登录码' }}</button>
  </div>
</template>
