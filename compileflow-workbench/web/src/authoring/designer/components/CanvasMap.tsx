import { BorderOuterOutlined } from '@ant-design/icons'
import type { Graph, Scroller } from '@antv/x6'
import { useEffect, useRef, useState, type PointerEvent } from 'react'
import { useTranslation } from 'react-i18next'

import { markGraphNavigated } from '../canvas/graphViewport'
import { useDesignerContext } from '../context'

function projection(graph: Graph) {
  const bounds = graph.getContentArea({ useCellGeometry: true })
  const center = bounds.getCenter()
  // Keep the camera visible even when the entire graph fits inside it.
  const area = graph.getGraphArea()
  const width = Math.max(
    bounds.width * 1.24,
    bounds.height * 2.48,
    area.width * 1.12,
    area.height * 2.16,
    160
  )
  const viewBox = [center.x - width / 2, center.y - width / 4, width, width / 2].join(' ')
  const nodes = graph.getNodes().map((node) => {
    const { x, y, width, height } = node.getBBox()
    const fill = node.shape.includes('-start')
      ? 'var(--success-main)'
      : node.shape.includes('-end')
        ? 'var(--error-main)'
        : 'var(--primary-400)'
    return { id: node.id, x, y, width, height, fill, selected: graph.isSelected(node) }
  })
  const paths = graph
    .getEdges()
    .map((edge) => {
      const view = graph.findViewByCell(edge)
      return view?.isEdgeView() ? view.getConnectionPathData() : ''
    })
    .join(' ')
  return { viewBox, nodes, paths, center, width }
}

function MapView({ graph }: { graph: Graph }) {
  const { t } = useTranslation()
  const camera = useRef<SVGRectElement>(null)
  const svg = useRef<SVGSVGElement>(null)
  const [map, setMap] = useState(() => projection(graph))

  useEffect(() => {
    const scroller = (graph.getPlugin('scroller') as Scroller).container
    let frame = 0
    let dirty = false
    const refresh = () => {
      if (frame) return
      frame = requestAnimationFrame(() => {
        frame = 0
        if (dirty) setMap(projection(graph))
        dirty = false
        // A camera change only moves this rectangle. Do not traverse the graph on scroll.
        const area = graph.getGraphArea()
        for (const key of ['x', 'y', 'width', 'height'] as const) {
          camera.current?.setAttribute(key, String(area[key]))
        }
      })
    }
    const rebuild = () => {
      dirty = true
      refresh()
    }
    const events = [
      'node:moved',
      'cell:added',
      'cell:removed',
      'selection:changed',
      'view:mounted',
      'render:done',
      'edge:change:source',
      'edge:change:target',
      'node:change:position',
      'node:change:size',
      'edge:change:vertices',
    ] as const
    for (const event of events) graph.on(event, rebuild)
    graph.on('scale', rebuild)
    scroller.addEventListener('scroll', refresh, { passive: true })
    const resize = new ResizeObserver(rebuild)
    resize.observe(scroller)
    refresh()
    return () => {
      for (const event of events) graph.off(event, rebuild)
      graph.off('scale', rebuild)
      scroller.removeEventListener('scroll', refresh)
      resize.disconnect()
      cancelAnimationFrame(frame)
    }
  }, [graph])

  const move = (x: number, y: number) => {
    graph.centerPoint(x, y)
    markGraphNavigated(graph)
  }
  const point = (event: PointerEvent<HTMLButtonElement>) => {
    const matrix = svg.current?.getScreenCTM()
    if (!matrix) return
    const { x, y } = new DOMPoint(event.clientX, event.clientY).matrixTransform(matrix.inverse())
    const { center, width } = map
    move(
      Math.min(center.x + width / 2, Math.max(center.x - width / 2, x)),
      Math.min(center.y + width / 4, Math.max(center.y - width / 4, y))
    )
  }

  return (
    <button
      className="studio-map"
      type="button"
      aria-label={t('studio.mapHint')}
      title={t('studio.mapHint')}
      onPointerDown={(event) => {
        if (event.button !== 0) return
        event.currentTarget.setPointerCapture(event.pointerId)
        point(event)
      }}
      onPointerMove={(event) => {
        if (event.currentTarget.hasPointerCapture(event.pointerId)) point(event)
      }}
      onKeyDown={(event) => {
        const unit = map.width / 12
        const { x, y } = graph.getGraphArea().getCenter()
        switch (event.key) {
          case 'ArrowLeft':
            move(x - unit, y)
            break
          case 'ArrowRight':
            move(x + unit, y)
            break
          case 'ArrowUp':
            move(x, y - unit)
            break
          case 'ArrowDown':
            move(x, y + unit)
            break
          default:
            return
        }
        event.preventDefault()
        event.stopPropagation()
      }}
      onClick={(event) => {
        if (event.detail === 0) move(map.center.x, map.center.y)
      }}
    >
      <svg aria-hidden="true" ref={svg} viewBox={map.viewBox} width="184" height="92">
        <path
          d={map.paths}
          fill="none"
          stroke="var(--text-secondary)"
          strokeOpacity=".62"
          strokeWidth="1.25"
          vectorEffect="non-scaling-stroke"
        />
        {map.nodes.map(({ id, selected, ...box }) => (
          <rect
            key={id}
            {...box}
            rx={Math.min(11, box.height / 3)}
            fillOpacity={selected ? 1 : 0.7}
            stroke={selected ? 'var(--primary-500)' : 'none'}
            vectorEffect="non-scaling-stroke"
            strokeWidth="2"
          />
        ))}
        <rect
          ref={camera}
          fill="var(--primary-400)"
          fillOpacity=".10"
          stroke="var(--primary-500)"
          vectorEffect="non-scaling-stroke"
          strokeWidth="1.5"
          rx="10"
        />
      </svg>
    </button>
  )
}

export function CanvasMap() {
  const { t } = useTranslation()
  const { graphRef } = useDesignerContext()
  const [graph, setGraph] = useState<Graph | null>(null)
  return (
    <>
      <button
        type="button"
        aria-pressed={!!graph}
        onClick={() => setGraph(graph ? null : graphRef.current)}
      >
        <BorderOuterOutlined aria-hidden="true" />
        {t('studio.map')}
      </button>
      {graph && <MapView graph={graph} />}
    </>
  )
}
