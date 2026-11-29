import type { Graph } from '@antv/x6'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { exportBoth } from '../canvasExport'

const namespace = 'http://www.w3.org/2000/svg'
const createObjectUrl = vi.fn((_blob: Blob) => 'blob:canvas-export')
const revokeObjectUrl = vi.fn()
const downloads: Array<{ href: string; filename: string }> = []

function createGraph(viewBox: string) {
  const toPng = vi.fn<Graph['toPNG']>((callback) => callback('data:image/png;base64,cG5n'))
  const toSvg = vi.fn<Graph['toSVG']>((callback, options) => {
    const svg = document.createElementNS(namespace, 'svg')
    svg.setAttribute('viewBox', viewBox)
    const content = document.createElementNS(namespace, 'g')
    content.setAttribute('id', 'graph-content')
    svg.appendChild(content)
    options?.beforeSerialize?.call(graph, svg)
    callback(new XMLSerializer().serializeToString(svg))
  })
  const graph = { toPNG: toPng, toSVG: toSvg } as unknown as Graph
  return { graph, toPng, toSvg }
}

async function exportedSvg(): Promise<SVGSVGElement> {
  const blob = createObjectUrl.mock.calls[0][0]
  const text = await new Promise<string>((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => resolve(String(reader.result))
    reader.onerror = () => reject(reader.error)
    reader.readAsText(blob)
  })
  return new DOMParser().parseFromString(text, 'image/svg+xml')
    .documentElement as unknown as SVGSVGElement
}

beforeEach(() => {
  downloads.length = 0
  createObjectUrl.mockClear()
  revokeObjectUrl.mockClear()
  vi.stubGlobal(
    'URL',
    class extends URL {
      static createObjectURL = createObjectUrl
      static revokeObjectURL = revokeObjectUrl
    }
  )
  vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (
    this: HTMLAnchorElement
  ) {
    downloads.push({ href: this.href, filename: this.download })
  })
})

afterEach(() => {
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

describe('canvas image export', () => {
  it.each([
    [120, 80, 360, 240],
    [-120, -80, 360, 240],
    [0, 0, 360, 240],
  ])(
    'covers the entire SVG viewBox %j %j %j %j with the theme background',
    async (x, y, width, height) => {
      const { graph, toPng } = createGraph([x, y, width, height].join(' '))

      await exportBoth(graph, { filename: 'flow', backgroundColor: '#141414' })

      const svg = await exportedSvg()
      const background = svg.firstElementChild
      expect(background?.localName).toBe('rect')
      expect(Number(background?.getAttribute('x') ?? 0)).toBe(x)
      expect(Number(background?.getAttribute('y') ?? 0)).toBe(y)
      expect(background?.getAttribute('width')).toBe(String(width))
      expect(background?.getAttribute('height')).toBe(String(height))
      expect(background?.getAttribute('fill')).toBe('#141414')
      expect(svg.lastElementChild?.id).toBe('graph-content')
      expect(toPng).toHaveBeenCalledWith(
        expect.any(Function),
        expect.objectContaining({ backgroundColor: '#141414' })
      )
      expect(downloads).toEqual([
        { href: 'data:image/png;base64,cG5n', filename: 'flow.png' },
        { href: 'blob:canvas-export', filename: 'flow.svg' },
      ])
      expect(revokeObjectUrl).toHaveBeenCalledExactlyOnceWith('blob:canvas-export')
    }
  )

  it('keeps a transparent SVG free of a background rectangle', async () => {
    const { graph } = createGraph('120 80 360 240')

    await exportBoth(graph, { filename: 'flow', backgroundColor: 'transparent' })

    const svg = await exportedSvg()
    expect(svg.querySelector('rect')).toBeNull()
    expect(svg.firstElementChild?.id).toBe('graph-content')
  })

  it('reports PNG generation failure without claiming or starting an SVG download', async () => {
    const { graph, toPng, toSvg } = createGraph('0 0 360 240')
    toPng.mockImplementation((callback) => callback(''))

    await expect(exportBoth(graph, { filename: 'flow', backgroundColor: '#fff' })).rejects.toThrow(
      'PNG generation failed'
    )

    expect(toSvg).not.toHaveBeenCalled()
    expect(downloads).toEqual([])
    expect(createObjectUrl).not.toHaveBeenCalled()
  })

  it('reports SVG generation failure without creating a broken SVG download', async () => {
    const { graph, toSvg } = createGraph('0 0 360 240')
    toSvg.mockImplementation((callback) => callback(''))

    await expect(exportBoth(graph, { filename: 'flow', backgroundColor: '#fff' })).rejects.toThrow(
      'SVG generation failed'
    )

    expect(downloads).toEqual([{ href: 'data:image/png;base64,cG5n', filename: 'flow.png' }])
    expect(createObjectUrl).not.toHaveBeenCalled()
  })
})
