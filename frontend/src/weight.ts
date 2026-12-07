import { computed, inject, ref, type InjectionKey, type Ref } from 'vue'
import { weightParts, type WeightUnit } from './weight-values'

export type { WeightUnit } from './weight-values'
export interface Preferences { weightUnit: WeightUnit }
export const weightUnitKey: InjectionKey<Readonly<Ref<WeightUnit>>> = Symbol('weight-unit')

const priceFormat = new Intl.NumberFormat('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })

export function useWeight() {
  const preference = inject(weightUnitKey, ref<WeightUnit>('JIN'))
  const unitLabel = computed(() => preference.value === 'GRAM' ? '克/千克' : '斤')
  const priceUnit = computed(() => preference.value === 'GRAM' ? '元/500g' : '元/斤')
  const unitPriceLabel = (unit: string | null | undefined = '斤', measureType?: 'COUNT' | 'WEIGHT' | null) => {
    const isWeight = measureType ? measureType === 'WEIGHT' : unit === '斤'
    return isWeight ? priceUnit.value : '元/' + (unit || '件')
  }
  const unitPriceText = (value: number | null | undefined, unit: string | null | undefined = '斤', measureType?: 'COUNT' | 'WEIGHT' | null) =>
    value == null ? '未设置' : priceFormat.format(value) + ' ' + unitPriceLabel(unit, measureType)
  const parts = (value: number, unit: string | null | undefined = '斤', measureType?: 'COUNT' | 'WEIGHT' | null) =>
    measureType === 'COUNT' ? { value, unit: unit || '' } : weightParts(value, preference.value, unit || '')
  const displayUnit = (unit: string | null | undefined = '斤', value?: number, measureType?: 'COUNT' | 'WEIGHT' | null) => {
    if (measureType === 'COUNT') return unit || ''
    return value === undefined ? (unit === '斤' ? unitLabel.value : unit || '') : parts(value, unit, measureType).unit
  }
  const formatWeight = (value: number, unit: string | null | undefined = '斤', measureType?: 'COUNT' | 'WEIGHT' | null) =>
    new Intl.NumberFormat('zh-CN', { maximumFractionDigits: 4 }).format(parts(value, unit, measureType).value)
  const weightText = (value: number, unit: string | null | undefined = '斤', measureType?: 'COUNT' | 'WEIGHT' | null) =>
    formatWeight(value, unit, measureType) + ' ' + displayUnit(unit, value, measureType)
  return { preference, unitLabel, displayUnit, formatWeight, weightText, priceUnit, unitPriceLabel, unitPriceText }
}
