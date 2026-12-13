export interface LabelSettings {
  mode: 'label' | 'a4'
  codeType: 'wechat' | 'h5'
  landscape: boolean
  width: number | ''
  height: number | ''
  margin: number | ''
  gap: number | ''
}

export const defaultLabel: LabelSettings = { mode: 'label', codeType: 'wechat', landscape: false, width: 30, height: 40, margin: 0.5, gap: 0 }

export function labelImage(id: number, type: LabelSettings['codeType'], images: Map<number, string>) {
  return type === 'h5' ? '/api/slots/' + id + '/qrcode' : images.get(id)
}

export async function loadWechatLabels(ids: number[], images: Map<number, string>,
  fetchImage: (id: number) => Promise<string>, cancelled: () => boolean) {
  const queue = [...new Set(ids)].filter(id => !images.has(id))
  let next = 0
  let failure: Error | undefined
  async function load() {
    while (!failure && !cancelled() && next < queue.length) {
      const id = queue[next++]
      try {
        const png = await fetchImage(id)
        if (!png) throw new Error('微信方形码为空')
        images.set(id, 'data:image/png;base64,' + png)
      } catch (error) {
        failure ??= error instanceof Error ? error : new Error('微信方形码加载失败')
      }
    }
  }
  // Bound the number of outstanding requests even for an entire warehouse.
  await Promise.all([load(), load(), load()])
  if (failure) throw failure
}

export function orientLabel(settings: LabelSettings, landscape: boolean): LabelSettings {
  if (settings.landscape === landscape) return settings
  return { ...settings, landscape, width: settings.height, height: settings.width }
}

// All lengths, including the font size, are in millimetres.
export function labelPaper(settings: LabelSettings) {
  const { landscape } = settings
  const a4 = settings.mode === 'a4'
  const { width, height, margin, gap } = a4
    ? { width: landscape ? 297 : 210, height: landscape ? 210 : 297, margin: 10, gap: 12 }
    : settings
  if (width === '' || height === '' || !Number.isFinite(width) || !Number.isFinite(height)
    || width < 5 || height < 5 || width > 500 || height > 500) return '纸宽和纸高请填写 5 到 500 毫米之间的数值。'
  if (margin === '' || gap === '' || !Number.isFinite(margin) || !Number.isFinite(gap) || margin < 0 || gap < 0)
    return '外边距和图文间距请填写 0 或正数。'

  // In landscape the caption runs from bottom to top along the right edge.
  const lineWidth = (landscape ? height : width) - 2 * margin
  const available = (landscape ? width : height) - 2 * margin - gap
  if (Math.min(lineWidth, available) < 5) return '可用空间太小，请减小外边距或图文间距。'
  return { width, height, gap, landscape, lineWidth, available, maxFont: a4 ? 48 * 25.4 / 72 : Infinity }
}

export type LabelPaper = Exclude<ReturnType<typeof labelPaper>, string>

export function labelLayout(paper: LabelPaper, code: string) {
  const { lineWidth, available, maxFont } = paper
  // The PNG includes the QR quiet zone. Keep it intact, even at zero gap.
  const textHeight = Math.max(available - lineWidth, available * 0.2)
  const lineCount = Math.max(1, Math.ceil(code.length / 14))
  const chars = Math.max(1, Math.ceil(code.length / lineCount))
  const caption = Array.from({ length: lineCount }, (_, i) => code.slice(i * chars, (i + 1) * chars)).join('\n')
  // Allow a little extra width for different monospace fonts.
  const font = Math.min(maxFont, lineWidth / (0.62 * chars), textHeight / (1.1 * lineCount))
  const side = Math.min(lineWidth, available - font * 1.1 * lineCount)
  return { side, font, caption }
}
