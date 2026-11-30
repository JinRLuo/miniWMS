<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import AppSelect from './AppSelect.vue'
import { useWeight } from '../weight'
import { fromInputWeight, inputStep, parseWeightInput, toInputWeight, type InputWeightUnit } from '../weight-values'

const props = defineProps<{ modelValue: number | '' | null; id: string; label: string; max?: number; allowZero?: boolean; required?: boolean; placeholder?: string }>()
const emit = defineEmits<{ 'update:modelValue': [value: number | ''] }>()
const { preference } = useWeight()
const choice = ref<InputWeightUnit>(preference.value)
const unitOptions = [{ value: 'GRAM', label: '克（g）' }, { value: 'KILOGRAM', label: '千克（kg）' }] as const
const raw = ref('')
const input = ref<HTMLInputElement>()
const step = computed(() => inputStep(choice.value))
const inputMax = computed(() => toInputWeight(props.max ?? 2147483647, choice.value))
function showValue() { raw.value = props.modelValue === '' || props.modelValue === null ? '' : String(toInputWeight(props.modelValue, choice.value)) }
function validity() {
  let message = ''
  if (raw.value !== '') {
    try { parseWeightInput(raw.value, choice.value, props.allowZero) } catch (error) { message = (error as Error).message }
  }
  input.value?.setCustomValidity(message)
}
watch(() => props.modelValue, value => {
  if (raw.value === '' ? value !== '' && value !== null : fromInputWeight(Number(raw.value), choice.value) !== value) showValue()
  validity()
}, { immediate: true })
watch(preference, value => { choice.value = value; showValue(); validity() })
function entered(event: Event) {
  raw.value = (event.target as HTMLInputElement).value
  validity()
  emit('update:modelValue', raw.value === '' ? '' : fromInputWeight(Number(raw.value), choice.value))
}
function changeUnit(value: InputWeightUnit) {
  if (raw.value !== '') {
    try { parseWeightInput(raw.value, choice.value, props.allowZero) }
    catch { input.value?.reportValidity(); return }
  }
  choice.value = value
  showValue(); validity()
}
</script>

<template>
  <div class="weight-input-control">
    <input :id="id" ref="input" :value="raw" type="number" inputmode="decimal" :aria-label="label" :min="allowZero ? 0 : step" :max="inputMax" :step="step" :required="required" :placeholder="placeholder" @input="entered">
    <AppSelect v-if="preference === 'GRAM'" class="weight-unit-select" :model-value="choice" :label="label + '单位'" :options="unitOptions" @update:model-value="changeUnit" />
    <span v-else class="weight-input-unit">斤</span>
  </div>
</template>
