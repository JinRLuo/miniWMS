export type WeightUnit = 'JIN' | 'GRAM'
export type InputWeightUnit = WeightUnit | 'KILOGRAM'

export const inputFactor = (unit: InputWeightUnit) => unit === 'GRAM' ? 500 : unit === 'KILOGRAM' ? 0.5 : 1
export const inputStep = (unit: InputWeightUnit) => unit === 'GRAM' ? 0.5 : unit === 'KILOGRAM' ? 0.0005 : 0.001
export const toInputWeight = (base: number, unit: InputWeightUnit) => Number((base * inputFactor(unit)).toFixed(6))
export const fromInputWeight = (value: number, unit: InputWeightUnit) => value / inputFactor(unit)

export function weightParts(base: number, preference: WeightUnit, unit = '斤') {
  if (preference !== 'GRAM' || unit !== '斤') return { value: base, unit }
  const grams = Number((base * 500).toFixed(6))
  return Math.abs(grams) >= 1000 ? { value: Number((grams / 1000).toFixed(6)), unit: 'kg' } : { value: grams, unit: 'g' }
}

export function parseWeightInput(raw: string, unit: InputWeightUnit, allowZero = false) {
  const text = raw.trim()
  if (!/^\d+(?:\.\d+)?$/.test(text)) throw new Error('请输入有效的重量')
  const value = Number(text)
  const base = fromInputWeight(value, unit)
  if (!Number.isFinite(base) || base < 0 || (!allowZero && base === 0) || base > 2147483647)
    throw new Error(allowZero ? '重量超出允许范围' : '请输入大于 0 且不超过上限的重量')
  const fraction = (text.split('.')[1] || '').replace(/0+$/, '')
  const valid = unit === 'GRAM' ? fraction === '' || fraction === '5'
    : unit === 'KILOGRAM' ? fraction.length <= 4 && Number(fraction.padEnd(4, '0')) % 5 === 0
      : fraction.length <= 3
  if (!valid) throw new Error(unit === 'JIN' ? '重量最小精度为 0.001 斤' : '重量最小精度为 0.5g（0.0005kg）')
  return Number(base.toFixed(3))
}
