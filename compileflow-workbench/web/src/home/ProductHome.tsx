import {
  ArrowRightOutlined,
  ApartmentOutlined,
  BookOutlined,
  CodeOutlined,
  PauseOutlined,
  CaretRightFilled,
  CloseOutlined,
  ArrowUpOutlined,
  EditOutlined,
} from '@ant-design/icons'
import { useEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Link } from 'react-router-dom'

import { findBuiltInExample } from '@/shared/api/builtInExamples'
import { getExample } from '@/shared/api/examples'
import { HubSurface } from '@/shared/components/page'
import { StudioStage } from '@/shared/components/page/StudioStage'
import { APP_BUILD_CONFIG, isStandaloneMode } from '@/shared/config/buildConfig'
import type { Example, ProcessModelType } from '@/shared/contracts'
import { useMediaQuery } from '@/shared/hooks/useMediaQuery'
import { usePageTitle } from '@/shared/hooks/usePageTitle'
import {
  buildDesignerRoute,
  createLearnExampleDetailPath,
  ROUTES,
} from '@/shared/navigation/routes'
import { usePreviewGraph, type PreviewGraph } from '@/shared/processes/presentation/FlowPreview'
import { FlowScene } from '@/shared/processes/presentation/FlowScene'
import { layoutScene } from '@/shared/processes/presentation/sceneLayout'

import { EngineArt } from './EngineArt'
import styles from './ProductHome.module.css'

const SHOWCASES = {
  TBBPM: { id: 'learn.tbbpm.parallel', concept: 'landing.parallel' },
  BPMN: { id: 'learn.bpmn.branch-selection', concept: 'landing.branch' },
} as const

function useShowcaseExample(model: ProcessModelType) {
  const id = SHOWCASES[model].id
  const [remote, setRemote] = useState<{ id: string; example: Example | null }>()
  useEffect(() => {
    if (APP_BUILD_CONFIG.useBuiltInExamples) return
    let cancelled = false
    void getExample(id).then(
      (example) => {
        if (!cancelled) setRemote({ id, example })
      },
      () => {
        if (!cancelled) setRemote({ id, example: null })
      }
    )
    return () => {
      cancelled = true
    }
  }, [id])

  const candidate = APP_BUILD_CONFIG.useBuiltInExamples
    ? findBuiltInExample(id)
    : remote?.id === id
      ? (remote.example ?? undefined)
      : undefined
  const resolved = candidate?.modelType === model && candidate.code ? candidate : undefined
  // An unavailable host must not turn a product preview into an empty dashboard.
  // The bundled definition is explicitly labeled; only link to that example when resolved.
  return { example: resolved ?? findBuiltInExample(id), resolved: Boolean(resolved) }
}

// Match an unambiguous, literal node attribute only. Preserve the original XML byte for byte.
function Source({ xml, selectedId }: { xml: string; selectedId?: string }) {
  const { t } = useTranslation()
  const code = useRef<HTMLPreElement>(null)
  const lines = xml.split('\n')
  const matches = selectedId
    ? lines.filter((line) =>
        Array.from(line.matchAll(/\sid\s*=\s*(["'])(.*?)\1/g)).some(
          (match) => match[2] === selectedId
        )
      )
    : []
  useEffect(() => {
    const pre = code.current
    if (!pre) return
    const mark = pre.querySelector('mark')
    pre.scrollTop = mark ? mark.offsetTop - pre.clientHeight / 3 : 0
    pre.scrollLeft = 0
  }, [xml, selectedId])
  return (
    <pre className={styles.source} ref={code} tabIndex={0} aria-label={t('landing.sourceView')}>
      <code>
        {lines.map((line, i) => {
          const content = line + (i === lines.length - 1 ? '' : '\n')
          return matches.length === 1 && matches[0] === line ? (
            <mark key={i}>{content}</mark>
          ) : (
            <span key={i}>{content}</span>
          )
        })}
      </code>
    </pre>
  )
}

function NodeInspector({
  graph,
  selectedId,
  onClear,
  concept,
}: {
  graph?: PreviewGraph | null
  selectedId?: string
  onClear: () => void
  concept: string
}) {
  const { t } = useTranslation()
  const node = graph?.nodes.find((n) => n.id === selectedId)
  return (
    <div className={styles.inspector} data-testid="home-node-inspection" role="status">
      {node && graph ? (
        <>
          <strong>{node.name}</strong>
          <code>{node.type}</code>
          <span>
            {t('landing.incoming')}{' '}
            <b>{graph.edges.filter((e) => e.targetId === node.id).length}</b>
          </span>
          <span>
            {t('landing.outgoing')}{' '}
            <b>{graph.edges.filter((e) => e.sourceId === node.id).length}</b>
          </span>
          <button type="button" aria-label={t('landing.clearNode')} onClick={onClear}>
            <CloseOutlined />
          </button>
        </>
      ) : (
        <>
          <strong>{t(concept)}</strong>
          <span>{t('landing.inspectNodeHint')}</span>
        </>
      )}
    </div>
  )
}

interface SceneControlsProps {
  model: ProcessModelType
  diagram: boolean
  resolved: boolean
  playing: boolean
  canPlay: boolean
  onPlay: () => void
  onModel: (model: ProcessModelType) => void
  onView: (view: 'diagram' | 'xml') => void
}

function SceneControls({
  model,
  diagram,
  resolved,
  playing,
  canPlay,
  onPlay,
  onModel,
  onView,
}: SceneControlsProps) {
  const { t } = useTranslation()
  return (
    <div className={styles.console}>
      {diagram && canPlay && (
        <button
          type="button"
          className={styles.play}
          aria-label={t(playing ? 'landing.pause' : 'landing.animate')}
          title={t(playing ? 'landing.pause' : 'landing.animate')}
          onClick={onPlay}
        >
          {playing ? <PauseOutlined /> : <CaretRightFilled />}
        </button>
      )}
      <div role="group" aria-label={t('landing.modelSwitch')}>
        {(['TBBPM', 'BPMN'] as const).map((type) => (
          <button
            type="button"
            key={type}
            aria-pressed={model === type}
            onClick={() => onModel(type)}
          >
            {type}
          </button>
        ))}
      </div>
      <div role="group" aria-label={t('landing.viewSwitch')}>
        <button
          type="button"
          aria-pressed={diagram}
          onClick={() => onView('diagram')}
          aria-label={t('landing.diagramView')}
          title={t('landing.diagramView')}
        >
          <ApartmentOutlined />
          <span>{t('landing.diagramView')}</span>
        </button>
        <button
          type="button"
          aria-pressed={!diagram}
          onClick={() => onView('xml')}
          aria-label={t('landing.sourceView')}
          title={t('landing.sourceView')}
        >
          <CodeOutlined />
          <span>XML</span>
        </button>
      </div>
      <Link
        to={resolved ? createLearnExampleDetailPath(SHOWCASES[model].id) : ROUTES.LEARN_EXAMPLES}
      >
        {t(resolved ? 'landing.inspectExample' : 'home.docs')}{' '}
        <ArrowRightOutlined aria-hidden="true" />
      </Link>
    </div>
  )
}

function SceneCaption({
  model,
  graph,
  selectedId,
  onClear,
  resolved,
  diagram,
}: {
  model: ProcessModelType
  graph?: PreviewGraph | null
  selectedId?: string
  onClear: () => void
  diagram: boolean
  resolved: boolean
}) {
  const { t } = useTranslation()
  const config = SHOWCASES[model]
  return (
    <div className={styles.caption}>
      {diagram && (resolved || selectedId) ? (
        <NodeInspector
          graph={graph}
          selectedId={selectedId}
          onClear={onClear}
          concept={config.concept}
        />
      ) : (
        <span>{t(resolved ? 'landing.definitionPreview' : 'landing.bundledPreview')}</span>
      )}
      {!resolved && diagram && selectedId && <span>{t('landing.bundledPreview')}</span>}
      {resolved && (
        <Link
          to={buildDesignerRoute({ source: 'example', modelType: model, exampleId: config.id })}
          state={selectedId ? { exampleId: config.id, nodeId: selectedId } : undefined}
        >
          <EditOutlined /> {t(selectedId ? 'landing.editNode' : 'landing.editExample')}
        </Link>
      )}
    </div>
  )
}

function WorkflowShowcase() {
  const { t } = useTranslation()
  const [model, setModel] = useState<ProcessModelType>('TBBPM')
  const [view, setView] = useState<'diagram' | 'xml'>('diagram')
  const [selected, setSelected] = useState<{ xml: string; id: string }>()
  const reducedMotion = useMediaQuery('(prefers-reduced-motion: reduce)')
  const [motion, setMotion] = useState(true)
  const { example, resolved } = useShowcaseExample(model)
  const xml = example?.code ?? ''
  const { graph, status } = usePreviewGraph(xml, model)
  const selectedId = selected?.xml === xml ? selected.id : undefined
  const scene = graph ? layoutScene(graph) : null
  const playing = motion && !reducedMotion && !selectedId
  const diagram = view === 'diagram'
  if (!xml) return null
  return (
    <div className={styles.showcase} data-testid="home-showcase">
      <div className={styles.diagram}>
        {diagram ? (
          <div className={styles.viewport} data-flow-preview={status}>
            {graph?.nodes.length ? (
              <FlowScene
                graph={graph}
                scene={scene}
                label={t('landing.diagramView')}
                selectedId={selectedId}
                onSelect={(id) => setSelected(id === selectedId ? undefined : { xml, id })}
                playing={playing}
              />
            ) : (
              t(
                status === 'loading'
                  ? 'workspace.previewLoading'
                  : graph
                    ? 'workspace.previewEmpty'
                    : 'workspace.previewUnavailable'
              )
            )}
          </div>
        ) : (
          <Source xml={xml} selectedId={selectedId} />
        )}
      </div>
      <SceneControls
        model={model}
        diagram={diagram}
        resolved={resolved}
        playing={playing}
        canPlay={Boolean(scene) && !reducedMotion}
        onModel={(type) => {
          setModel(type)
          setSelected(undefined)
        }}
        onView={setView}
        onPlay={() => {
          setMotion(!playing)
          setSelected(undefined)
        }}
      />
      <SceneCaption
        model={model}
        graph={graph}
        selectedId={selectedId}
        onClear={() => setSelected(undefined)}
        resolved={resolved}
        diagram={diagram}
      />
    </div>
  )
}

function FlowSignature() {
  return (
    <svg aria-hidden="true" className={styles.signature} viewBox="0 0 236 24" fill="none">
      <defs>
        <linearGradient id="signature-ink">
          <stop stopColor="#8962ff" />
          <stop offset=".6" stopColor="#5751ff" />
          <stop offset="1" stopColor="#19bfff" />
        </linearGradient>
      </defs>
      <g stroke="url(#signature-ink)" strokeWidth="3.5" strokeLinecap="round">
        <path pathLength="1" d="M5 16 Q41 6 99 10 C133 12 138 20 164 17 S194 6 226 7" />
        <path pathLength="1" d="M99 10 C132 11 149 -2 177 6 Q194 12 207 9" />
      </g>
      <circle cx="227" cy="7" r="7" fill="#19bfff" opacity=".2" />
      <circle cx="227" cy="7" r="4" fill="#19bfff" />
    </svg>
  )
}

function ProductHero() {
  const { t } = useTranslation()
  return (
    <StudioStage className={styles.hero}>
      <div className={styles.copy}>
        <div className={styles.eyebrow}>
          <svg
            aria-hidden="true"
            width="32"
            height="18"
            viewBox="0 0 32 18"
            fill="none"
            stroke="currentColor"
            strokeWidth="2.2"
            strokeLinecap="round"
          >
            <path d="M1 9H6Q9 9 11 5T16 1H30M6 9Q9 9 11 13T16 17H30M16 9H30" />
          </svg>
          {t('landing.engineLabel')}
        </div>
        <h1>
          <span>
            {t('landing.title')}
            <FlowSignature />
          </span>
        </h1>
        <p>{t('landing.subtitle')}</p>
        <ul className={styles.highlights}>
          <li>{t('landing.deployTitle')}</li>
          <li>{t('landing.durableTitle')}</li>
          <li>{t('pageTitle.operate.monitoring')}</li>
        </ul>
        <div className={styles.actions}>
          <Link to={ROUTES.BUILD}>
            {t('landing.openStudio')} <ArrowRightOutlined aria-hidden="true" />
          </Link>
          <Link to={ROUTES.LEARN}>
            <BookOutlined aria-hidden="true" />
            {t('landing.openLearn')}
          </Link>
          <Link to={ROUTES.OPERATE}>
            {t(isStandaloneMode() ? 'standalone.exploreOperations' : 'landing.openOperate')}{' '}
            <ArrowRightOutlined aria-hidden="true" />
          </Link>
        </div>
        <div className={styles.foundation}>
          <span>Java</span>
          <span>Apache 2.0</span>
          <span>BPMN / TBBPM</span>
        </div>
      </div>
      <WorkflowShowcase />
    </StudioStage>
  )
}

const CAPABILITIES = [
  { name: 'Process', key: 'process', doc: 'quick-start/' },
  { name: 'Deploy', key: 'deploy', doc: 'hot-deploy/' },
  { name: 'Durable', key: 'durable', doc: 'durable-process/' },
] as const

function EngineCapabilities() {
  const { t, i18n } = useTranslation()
  const docs = `https://compileflow.github.io/${i18n.language.startsWith('zh') ? 'zh/' : ''}docs/`
  return (
    <section className={styles.capabilities} aria-labelledby="engine-capability-title">
      <div className={styles.sectionHeader}>
        <h2 id="engine-capability-title">{t('landing.engineTitle')}</h2>
        <p>{t('landing.engineDescription')}</p>
      </div>
      <div className={styles.capabilityGrid}>
        {CAPABILITIES.map(({ name, key, doc }) => (
          <a
            key={key}
            href={`${docs}${doc}`}
            target="_blank"
            rel="noopener noreferrer"
            data-capability={key}
          >
            <EngineArt kind={key} />
            <span>
              {name}
              <ArrowUpOutlined rotate={45} aria-hidden="true" />
            </span>
            <strong>{t(`landing.${key}Title`)}</strong>
            <p>{t(`landing.${key}Description`)}</p>
          </a>
        ))}
      </div>
      <p className={styles.boundary}>
        {t(isStandaloneMode() ? 'landing.localBoundary' : 'landing.connectedBoundary')}
      </p>
    </section>
  )
}

export default function ProductHome() {
  usePageTitle('pageTitle.home')
  return (
    <HubSurface className={styles.home}>
      <ProductHero />
      <EngineCapabilities />
    </HubSurface>
  )
}
