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
  const unitPriceText = (value: number | null | undefined) => value == null ? '未设置' : priceFormat.format(value) + ' ' + priceUnit.value
  const parts = (value: number, unit: string | null | undefined = '斤') => weightParts(value, preference.value, unit || '')
  const displayUnit = (unit: string | null | undefined = '斤', value?: number) => value === undefined
    ? unit === '斤' ? unitLabel.value : unit || '' : parts(value, unit).unit
  const formatWeight = (value: number, unit: string | null | undefined = '斤') =>
    new Intl.NumberFormat('zh-CN', { maximumFractionDigits: 4 }).format(parts(value, unit).value)
  const weightText = (value: number, unit: string | null | undefined = '斤') => formatWeight(value, unit) + ' ' + displayUnit(unit, value)
  return { preference, unitLabel, displayUnit, formatWeight, weightText, priceUnit, unitPriceText }
}
