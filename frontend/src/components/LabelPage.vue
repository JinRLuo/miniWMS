<script setup lang="ts">
import { computed } from 'vue'
import { labelLayout, type LabelPaper } from '../label-print'
import type { Slot } from '../model'

const props = defineProps<{ paper: LabelPaper; slot: Slot }>()
const layout = computed(() => labelLayout(props.paper, props.slot.code))
// Scale the same label to the preview card and to the physical page.
const length = (mm: number) => (100 * mm / props.paper.width) + 'cqw'
</script>

<template>
  <div class="label-page" :class="{ landscape: paper.landscape }" :style="{ aspectRatio: paper.width + ' / ' + paper.height }">
    <img :src="'/api/slots/' + slot.id + '/qrcode'" :alt="slot.code + ' 二维码'" :style="{ width: length(layout.side) }">
    <strong :style="{ fontSize: length(layout.font), [paper.landscape ? 'marginLeft' : 'marginTop']: length(paper.gap) }">{{ layout.caption }}</strong>
  </div>
</template>

<style scoped>
.label-page {
  container-type: inline-size;
  width: 100%;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  background: white;
  color: black;
}
img { display: block; flex: none; aspect-ratio: 1; image-rendering: pixelated; }
strong { flex: none; font: 700 1em/1.1 ui-monospace, monospace; white-space: pre; text-align: center; }
.landscape { flex-direction: row; }
.landscape strong { writing-mode: vertical-rl; text-orientation: sideways; transform: rotate(180deg); }
</style>
