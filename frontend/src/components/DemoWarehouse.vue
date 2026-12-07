<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { api, errorMessage } from '../api'
import type { Product, Shelf, Slot, Warehouse } from '../model'

const demo = ref<{ warehouse: Warehouse; products: Product[]; shelves: Shelf[]; slots: Slot[] }>()
const view = ref<'products' | 'shelves'>('products')
const error = ref('')
const racks = computed(() => {
  const { shelves = [], slots = [] } = demo.value || {}
  return shelves.map(shelf => ({ ...shelf, slots: slots.filter(slot => slot.shelfId === shelf.id) }))
})
async function load() {
  error.value = ''
  try { demo.value = await api('/auth/wechat/demo-warehouse') }
  catch (e) { error.value = errorMessage(e) }
}
onMounted(load)
</script>

<template>
  <section class="panel">
    <div class="panel-head report-heading">
      <div><h1>{{ demo?.warehouse.name || '演示仓库' }}</h1><p>只读示例 · 可按商品或货架查看库存</p></div>
      <div class="tabs compact">
        <button :class="{ selected: view === 'products' }" :aria-pressed="view === 'products'" @click="view = 'products'">按商品</button>
        <button :class="{ selected: view === 'shelves' }" :aria-pressed="view === 'shelves'" @click="view = 'shelves'">按货架</button>
      </div>
    </div>
    <p v-if="error" class="error panel-message" role="alert">{{ error }} <button class="text-button" @click="load">重试</button></p>
    <p v-else-if="!demo" class="empty" role="status">正在读取示例库存…</p>
    <div v-else-if="view === 'products'" class="table-scroll">
      <table>
        <thead><tr><th>商品</th><th>当前库存</th><th>预警值</th><th>库存状态</th></tr></thead>
        <tbody><tr v-for="p in demo.products" :key="p.id">
          <td>{{ p.name }}<small>{{ p.specification }}</small></td>
          <td>{{ p.quantity }} {{ p.unit }}</td><td>{{ p.warningLevel == null ? '—' : p.warningLevel + ' ' + p.unit }}</td>
          <td><span v-if="!p.quantity" class="badge out">缺货</span><span v-else-if="p.warningLevel != null && p.quantity < p.warningLevel" class="badge out">低库存</span><span v-else class="badge in">正常</span></td>
        </tr></tbody>
      </table>
    </div>
    <div v-else class="demo-racks">
      <section v-for="rack in racks" :key="rack.id">
        <h2>{{ rack.name }} <small>{{ rack.code }}</small></h2>
        <div v-for="slot in rack.slots" :key="slot.id" class="demo-slot">
          <small>第 {{ slot.layerNo }} 层</small><span>{{ slot.productName || '未绑定' }}</span>
          <strong>{{ slot.productId ? slot.quantity + ' ' + slot.unit : '—' }}</strong>
        </div>
      </section>
    </div>
  </section>
</template>
