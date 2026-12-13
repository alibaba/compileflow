import { useId } from 'react'

import { diagramNodeInteraction, FlowDiagram, type PreviewGraph } from './FlowPreview'
import styles from './FlowScene.module.css'
import type { layoutScene } from './sceneLayout'

type Scene = NonNullable<ReturnType<typeof layoutScene>>
type Tile = Scene['nodes'][number]['tile']

// Each keycap has its own light source, translucent base and inset symbol.
const colors = {
  mint: ['#66f5db', '#00c7ae', '#008E8A'],
  iris: ['#afa4ff', '#755bff', '#4835d9'],
  azure: ['#81d4ff', '#408bff', '#1262da'],
  rose: ['#ffafd7', '#ff6b9e', '#d63476'],
}
const symbols: Record<Tile, { color: keyof typeof colors; glyph: string }> = {
  start: { color: 'mint', glyph: 'M-9 -14Q-9 -17 -5 -15L17 -2Q20 0 17 2L-5 15Q-9 17 -9 14Z' },
  end: {
    color: 'rose',
    glyph: 'M-10 -12H10Q13 -12 13 -9V9Q13 12 10 12H-10Q-13 12 -13 9V-9Q-13 -12 -10 -12Z',
  },
  fork: {
    color: 'iris',
    glyph:
      'M-20 0H-10Q0 0 0 -10Q0 -15 7 -15H21M-10 0Q0 0 0 10Q0 15 7 15H21M16 -21L22 -15 16 -9M16 9L22 15 16 21',
  },
  join: {
    color: 'iris',
    glyph: 'M-20 -15H-12Q-5 -15 -5 -8Q-5 0 5 0H21M-20 15H-12Q-5 15 -5 8Q-5 0 5 0M14 -8L22 0 14 8',
  },
  script: { color: 'azure', glyph: 'M-11 -11L-23 0 -11 11M11 -11L23 0 11 11M5 -17L-5 17' },
  decision: { color: 'iris', glyph: 'M-14 -14L14 14M-14 14L14 -14' },
}

const face = 'M-58 -6L-11 -33Q0 -39 11 -33L58 -6Q68 0 58 6L11 33Q0 39 -11 33L-58 6Q-68 0 -58 -6Z'
const side = 'M-63 0V14Q-63 17 -58 20L-11 47Q0 53 11 47L58 20Q63 17 63 14V0Z'
const roundFace = 'M-45 0a45 26 0 1 0 90 0a45 26 0 1 0 -90 0'
const roundSide = 'M-45 0V14a45 26 0 0 0 90 0V0Z'

function ScenePaint({ id }: { id: string }) {
  return (
    <defs>
      <filter id={id + 'blur'} x="-60%" y="-80%" width="220%" height="270%">
        <feGaussianBlur stdDeviation="10" />
      </filter>
      {Object.entries(colors).map(([key, [light, mid, deep]]) => (
        <g key={key}>
          <linearGradient id={id + key} x2="0.35" y2="1">
            <stop stopColor={light} />
            <stop offset=".64" stopColor={mid} />
            <stop offset="1" stopColor={deep} />
          </linearGradient>
          <linearGradient id={id + key + 'side'}>
            <stop stopColor={mid} />
            <stop offset=".08" stopColor={light} />
            <stop offset=".22" stopColor={mid} />
            <stop offset=".48" stopColor={deep} />
            <stop offset=".52" stopColor={mid} />
            <stop offset=".84" stopColor={deep} />
            <stop offset="1" stopColor={mid} />
          </linearGradient>
        </g>
      ))}
      <linearGradient id={id + 'glass'} x2=".2" y2="1">
        <stop stopColor="white" />
        <stop offset=".6" stopColor="#f5f7ff" />
        <stop offset="1" stopColor="#cfddff" />
      </linearGradient>
      <linearGradient id={id + 'rim'}>
        <stop stopColor="white" />
        <stop offset=".25" stopColor="white" stopOpacity=".25" />
        <stop offset=".5" stopColor="white" />
        <stop offset=".8" stopColor="white" stopOpacity=".3" />
        <stop offset="1" stopColor="white" />
      </linearGradient>
      <pattern id={id + 'grid'} width="80" height="46" patternUnits="userSpaceOnUse" x="3" y="0">
        <path d="M0 23 40 0 80 23 40 46Z" fill="none" stroke="currentColor" strokeOpacity=".12" />
        <circle cx="40" r="2.1" fill="currentColor" opacity=".32" />
        <circle cy="23" r="2.1" fill="currentColor" opacity=".32" />
      </pattern>
      <marker
        id={id + 'arrow'}
        markerWidth="8"
        markerHeight="9"
        refX="6"
        refY="4.5"
        orient="auto"
        markerUnits="userSpaceOnUse"
      >
        <path d="M0 0L8 4.5L0 9Z" fill="currentColor" />
      </marker>
    </defs>
  )
}

function Keycap({ tile, id }: { tile: Tile; id: string }) {
  const { color, glyph } = symbols[tile]
  const round = tile === 'start' || tile === 'end'
  const top = round ? roundFace : face
  const wall = round ? roundSide : side
  const paint = (name: string) => 'url(#' + id + name + ')'
  const accent = paint(color + 'side')
  return (
    <>
      <path
        d={top}
        transform="translate(0 29)"
        fill={colors[color][2]}
        opacity=".34"
        filter={paint('blur')}
      />
      <g stroke={paint('rim')} strokeWidth="1.4">
        <path d={wall} fill={accent} opacity=".36" transform="translate(0 6) scale(1.06 .98)" />
        <path d={top} fill={paint('glass')} opacity=".88" transform="translate(0 6) scale(1.06)" />
        <path d={top} fill={accent} transform="translate(0 3) scale(.9)" />
      </g>
      <g className={styles.cap}>
        <g transform="translate(0 -17)">
          <path d={wall} fill={accent} stroke={paint('rim')} />
          <path
            d={top}
            fill={tile === 'script' ? paint('glass') : paint(color)}
            stroke="white"
            strokeWidth="1.6"
          />
          <path d={top} fill="none" stroke="#fff" opacity=".4" transform="scale(.93)" />
          <path
            d={glyph}
            transform="scale(1 .77) skewX(-9)"
            fill={round ? 'white' : 'none'}
            stroke={tile === 'script' ? colors[color][2] : 'white'}
            strokeWidth={round ? 1 : 5}
            strokeLinecap="round"
            strokeLinejoin="round"
          />
        </g>
      </g>
    </>
  )
}

interface SceneProps {
  graph: PreviewGraph
  scene: Scene | null
  label: string
  selectedId?: string
  onSelect: (id: string) => void
  playing: boolean
}

export function FlowScene({ graph, scene, label, selectedId, onSelect, playing }: SceneProps) {
  const id = useId().replace(/:/g, '')
  if (!scene)
    return (
      <FlowDiagram
        graph={graph}
        diagramLabel={label}
        onSelectNode={onSelect}
        selectedNodeId={selectedId}
        showEdgeLabels
      />
    )
  return (
    <svg
      role="group"
      aria-label={label}
      viewBox={scene.viewBox}
      className={styles.scene}
      data-playing={playing}
    >
      <ScenePaint id={id} />
      <g className={styles.grid} aria-hidden="true" pointerEvents="none">
        <rect width="100%" height="100%" fill={`url(#${id}grid)`} />
        {[
          [123, 46],
          [163, 299],
          [443, 322],
          [603, 230],
          [283, 46],
          [563, 23],
          [43, 184],
          [683, 184],
        ].map(([x, y], i) => (
          <path
            key={x}
            d="M-6 0Q0 -1 0 -7Q1 0 6 0Q0 1 0 7Q-1 0 -6 0"
            transform={`translate(${x} ${y}) scale(${i % 3 === 0 ? 1.5 : 0.75})`}
            fill={i % 2 ? '#5fafff' : '#a291ff'}
          />
        ))}
      </g>
      {scene.paths.map(({ edge, path }) => (
        <path
          key={edge.id}
          data-connection-id={edge.id}
          d={path}
          markerEnd={`url(#${id}arrow)`}
          strokeWidth={selectedId && [edge.sourceId, edge.targetId].includes(selectedId) ? 5 : 3}
          stroke={
            selectedId && [edge.sourceId, edge.targetId].includes(selectedId)
              ? 'var(--primary-500)'
              : 'currentColor'
          }
          fill="none"
          opacity={!selectedId || [edge.sourceId, edge.targetId].includes(selectedId) ? 1 : 0.24}
        >
          <title>{edge.condition || edge.name}</title>
        </path>
      ))}
      {scene.paths.map(({ edge, path, delay, label: caption, labelY }) => (
        <g key={edge.id} pointerEvents="none">
          <path
            className={styles.pulse}
            d={path}
            fill="none"
            pathLength="100"
            strokeLinecap="round"
            strokeDasharray="20 110"
            strokeWidth="6"
            style={{ animationDelay: delay - 2.85 + 's' }}
          />
          {caption && (
            <text x="434" y={labelY}>
              {caption.length > 22 ? caption.slice(0, 21) + '…' : caption}
            </text>
          )}
        </g>
      ))}
      {scene.nodes.map(({ node, tile, x, y }) => (
        <g
          key={node.id}
          data-element-id={node.id}
          transform={`translate(${x} ${y})`}
          className={styles.tile}
          {...diagramNodeInteraction(node, selectedId === node.id, onSelect)}
        >
          <title>{node.name}</title>
          <rect x="-62" y="-55" width="124" height="135" fill="transparent" />
          <Keycap tile={tile} id={id} />
          <text y="76">{node.name.length > 19 ? node.name.slice(0, 18) + '…' : node.name}</text>
        </g>
      ))}
    </svg>
  )
}
