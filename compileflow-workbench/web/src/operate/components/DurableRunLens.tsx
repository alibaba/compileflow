import { ApartmentOutlined, AimOutlined } from '@ant-design/icons'
import { Select } from 'antd'
import { useEffect, useMemo, useState } from 'react'
import { useTranslation } from 'react-i18next'

import type { DurableDefinition, DurableWork } from '@/shared/api/durable'
import {
  FlowDiagram,
  projectFlowPreview,
  readFlowDefinition,
} from '@/shared/processes/presentation/FlowPreview'
import {
  buildNodeSearchIndex,
  normalizeNodeQuery,
} from '@/shared/processes/presentation/nodeSearchIndex'
import type { ProcessNode, UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'

import styles from './DurableRunLens.module.css'
import { OccurrenceEvidence } from './OccurrenceEvidence'
import { projectActiveOccurrences, type ActiveOccurrence } from './runLensProjection'

interface LensProps {
  definition: DurableDefinition
  work: { items: DurableWork[]; nextCursor: string | null } | null
  error: string | null
  loading: boolean
  onReviewEffect?: (effect: NonNullable<DurableWork['effect']>) => void
}

function useFrozenDefinition(definition: DurableDefinition) {
  const { xml, modelType, definitionDigest, runId } = definition
  const [result, setResult] = useState<{
    xml: string
    digest: string
    modelType: DurableDefinition['modelType']
    runId: string
    model: UnifiedProcessDefinition | null
  }>()
  useEffect(() => {
    let live = true
    void readFlowDefinition(xml, modelType).then(
      (model) => {
        if (live) setResult({ xml, digest: definitionDigest, modelType, runId, model })
      },
      () => {
        if (live) setResult({ xml, digest: definitionDigest, modelType, runId, model: null })
      }
    )
    return () => {
      live = false
    }
  }, [xml, modelType, definitionDigest, runId])
  return result?.xml === xml &&
    result.digest === definitionDigest &&
    result.modelType === modelType &&
    result.runId === runId
    ? result
    : undefined
}

function ActiveOccurrenceList({
  occurrences,
  selected,
  onSelect,
}: {
  occurrences: ReturnType<typeof projectActiveOccurrences>['occurrences']
  selected: string | null
  onSelect: (key: string) => void
}) {
  const { t } = useTranslation()
  return (
    <ul
      className={styles.occurrences}
      aria-label={t('durable.lensActive')}
      data-testid="lens-occurrence-list"
    >
      {occurrences.map((item) => (
        <li key={item.key}>
          <button
            type="button"
            aria-pressed={selected === item.key}
            onClick={() => onSelect(item.key)}
          >
            <span className={styles.occurrenceKind}>{item.kind}</span>
            <strong>{item.name}</strong>
            <small>
              {item.elementId} · #{item.sequence}
            </small>
            <small>
              {t('durable.occurrence')}: {item.frontierId}
            </small>
            {item.detail && <code>{item.detail}</code>}
          </button>
        </li>
      ))}
    </ul>
  )
}

function TopologyNodePicker({
  nodes,
  selectedNodeId,
  onSelectNode,
}: {
  nodes: readonly ProcessNode[]
  selectedNodeId?: string
  onSelectNode: (id: string) => void
}) {
  const { t } = useTranslation()
  const options = useMemo(
    () =>
      buildNodeSearchIndex(nodes, t).map((entry) => ({
        value: entry.node.id,
        label: entry.label + ' · ' + entry.node.id,
        terms: entry.terms,
      })),
    [nodes, t]
  )
  return (
    <div className={styles.nodePicker}>
      <label>{t('durable.lensLocateNode')}</label>
      <Select
        size="small"
        aria-label={t('durable.lensLocateNode')}
        value={selectedNodeId}
        placeholder={t('durable.lensLocateHint')}
        options={options}
        showSearch
        filterOption={(input, option) =>
          Boolean(option?.terms.some((term) => term.includes(normalizeNodeQuery(input))))
        }
        onChange={onSelectNode}
        popupMatchSelectWidth={true}
      />
    </div>
  )
}

function FrozenTopology({
  model,
  scope,
  onScope,
  counts,
  selectedNodeId,
  onSelectNode,
}: {
  model: UnifiedProcessDefinition
  scope: string | null
  onScope: (scope: string | null) => void
  counts: ReadonlyMap<string, number>
  selectedNodeId?: string
  onSelectNode: (id: string) => void
}) {
  const { t } = useTranslation()
  const overview = useMemo(() => projectFlowPreview(model, scope), [model, scope])
  const context = useMemo(
    () => (!overview && selectedNodeId ? projectFlowPreview(model, scope, selectedNodeId) : null),
    [overview, model, scope, selectedNodeId]
  )
  const graph = overview ?? context
  const scopedNodes = useMemo(
    () => model.nodes.filter((node) => (node.parentId ?? null) === scope),
    [model, scope]
  )
  const scopeSize = scopedNodes.length
  const scopeEdgeCount = useMemo(() => {
    const ids = new Set(scopedNodes.map((node) => node.id))
    return model.connections.filter((edge) => ids.has(edge.sourceId) && ids.has(edge.targetId))
      .length
  }, [model.connections, scopedNodes])
  const scopeIds = new Set(model.nodes.flatMap((node) => (node.parentId ? [node.parentId] : [])))
  return (
    <div className={styles.canvas}>
      <div className={styles.canvasHeader}>
        <span>
          <ApartmentOutlined aria-hidden="true" />{' '}
          {t(context ? 'durable.lensContextTopology' : 'durable.lensTopology')}
        </span>
        <select
          aria-label={t('durable.lensScope')}
          value={scope ?? ''}
          onChange={(event) => onScope(event.target.value || null)}
        >
          <option value="">{t('durable.lensRoot')}</option>
          {model.nodes
            .filter((node) => scopeIds.has(node.id))
            .map((node) => (
              <option key={node.id} value={node.id}>
                {node.name || node.id}
              </option>
            ))}
        </select>
      </div>
      {!overview && scopeSize > 0 && (
        <TopologyNodePicker
          nodes={scopedNodes}
          selectedNodeId={selectedNodeId}
          onSelectNode={onSelectNode}
        />
      )}
      <div
        className={styles.graph}
        data-testid="durable-lens-graph"
        data-topology-view={context ? 'context' : overview ? 'scope' : 'unavailable'}
      >
        {graph && graph.nodes.length > 0 ? (
          <FlowDiagram
            graph={graph}
            activeCounts={counts}
            selectedNodeId={selectedNodeId}
            showEdgeLabels
            onSelectNode={onSelectNode}
            diagramLabel={t(context ? 'durable.lensContextTopology' : 'durable.lensTopology')}
          />
        ) : (
          <span>
            {t(
              !overview && !selectedNodeId && scopeSize > 0
                ? 'durable.lensLocateHint'
                : 'durable.lensGraphUnavailable'
            )}
          </span>
        )}
      </div>
      <div className={styles.caption}>
        {context && (
          <div className={styles.contextNotice}>
            {t('durable.lensContextNotice', { shown: context.nodes.length, total: scopeSize })}{' '}
            {t('durable.lensContextEdges', { shown: context.edges.length, total: scopeEdgeCount })}
          </div>
        )}
        {t('durable.lensNeutral')}
      </div>
    </div>
  )
}

type EvidenceState = 'loading' | 'unavailable' | 'ready'

function OccurrenceInspector({
  evidence,
  state,
  selected,
  onSelect,
  node,
  occurrence,
  missingOccurrence,
  onReviewEffect,
}: {
  evidence: ReturnType<typeof projectActiveOccurrences>
  state: EvidenceState
  selected: string | null
  onSelect: (key: string) => void
  node?: ProcessNode
  occurrence?: ActiveOccurrence
  missingOccurrence: boolean
  onReviewEffect?: LensProps['onReviewEffect']
}) {
  const { t } = useTranslation()
  return (
    <aside className={styles.inspector}>
      <div className={styles.inspectorHeader}>
        <AimOutlined aria-hidden="true" />
        <strong>{t('durable.lensActive')}</strong>
        <span>{evidence.occurrences.length}</span>
      </div>
      <p>
        {t(
          state === 'loading'
            ? 'durable.lensRefreshing'
            : state === 'unavailable'
              ? 'durable.lensWorkUnavailable'
              : 'durable.lensPageOnly'
        )}
      </p>
      {evidence.ambiguousDefinition && <p role="status">{t('durable.lensCallAmbiguity')}</p>}
      {evidence.unmapped > 0 && (
        <p role="status">{t('durable.lensUnmapped', { count: evidence.unmapped })}</p>
      )}
      {state === 'ready' && evidence.occurrences.length === 0 && <p>{t('durable.lensNone')}</p>}
      {evidence.occurrences.length > 0 && (
        <ActiveOccurrenceList
          occurrences={evidence.occurrences}
          selected={selected}
          onSelect={onSelect}
        />
      )}
      {node && (
        <OccurrenceEvidence
          node={node}
          occurrence={occurrence}
          ready={state === 'ready'}
          missingOccurrence={missingOccurrence}
          onReviewEffect={onReviewEffect}
        />
      )}
    </aside>
  )
}

type LensSelection = { nodeId: string; occurrenceKey?: string }

function resolveLensSelection(
  model: UnifiedProcessDefinition,
  occurrences: ActiveOccurrence[],
  selection: LensSelection | null,
  manualScope: string | null | undefined
) {
  const selectedNode = model.nodes.find((node) => node.id === selection?.nodeId)
  const scope =
    manualScope === undefined
      ? selectedNode
        ? (selectedNode.parentId ?? null)
        : (occurrences[0]?.scope ?? null)
      : manualScope
  const scopedOccurrences = occurrences.filter((item) => item.scope === scope)
  const node =
    selectedNode && (selectedNode.parentId ?? null) === scope
      ? selectedNode
      : model.nodes.find((node) => node.id === scopedOccurrences[0]?.elementId)
  const candidates = occurrences.filter((item) => item.elementId === node?.id)
  // An explicitly selected occurrence is an exact identity, not a node-level hint.
  // A refreshed page must never silently substitute a sibling occurrence.
  const requestedKey = selection?.occurrenceKey
  const selected = requestedKey
    ? candidates.find((item) => item.key === requestedKey)
    : candidates[0]
  return { scope, node, selected, missingOccurrence: Boolean(requestedKey && !selected) }
}

function FrozenRunMap({
  model,
  work,
  error,
  loading,
  onReviewEffect,
}: {
  model: UnifiedProcessDefinition
  work: LensProps['work']
  error: string | null
  loading: boolean
  onReviewEffect?: LensProps['onReviewEffect']
}) {
  const state: EvidenceState = loading ? 'loading' : error || !work ? 'unavailable' : 'ready'
  // Failed reads and refreshes must never appear as newly confirmed active work.
  const evidence = useMemo(
    () => projectActiveOccurrences(model, state === 'ready' && work ? work.items : []),
    [model, work, state]
  )
  const [selection, setSelection] = useState<LensSelection | null>(null)
  const [manualScope, setManualScope] = useState<string | null | undefined>(undefined)
  const { scope, node, selected, missingOccurrence } = resolveLensSelection(
    model,
    evidence.occurrences,
    selection,
    manualScope
  )
  const onScope = (value: string | null) => {
    setManualScope(value)
    setSelection(null)
  }
  const onSelectOccurrence = (key: string) => {
    const item = evidence.occurrences.find((candidate) => candidate.key === key)
    if (item) {
      setSelection({ nodeId: item.elementId, occurrenceKey: item.key })
      setManualScope(item.scope)
    }
  }
  const onSelectNode = (id: string) => setSelection({ nodeId: id })

  return (
    <div className={styles.body}>
      <FrozenTopology
        model={model}
        scope={scope}
        onScope={onScope}
        counts={evidence.counts}
        selectedNodeId={node?.id}
        onSelectNode={onSelectNode}
      />
      <OccurrenceInspector
        evidence={evidence}
        state={state}
        selected={selected?.key ?? null}
        node={node}
        occurrence={selected}
        missingOccurrence={missingOccurrence}
        onSelect={onSelectOccurrence}
        onReviewEffect={onReviewEffect}
      />
    </div>
  )
}

export default function DurableRunLens({
  definition,
  work,
  error,
  loading,
  onReviewEffect,
}: LensProps) {
  const { t } = useTranslation()
  const frozen = useFrozenDefinition(definition)
  return (
    <section className={styles.lens} aria-label={t('durable.lensTitle')}>
      <header className={styles.header}>
        <div>
          <h2>{t('durable.lensTitle')}</h2>
          <p>{t('durable.lensDescription')}</p>
        </div>
        <span className={styles.source}>
          <span aria-hidden="true">◇</span> {definition.modelType} · {t('durable.lensFrozen')}
        </span>
      </header>
      {frozen?.model ? (
        <FrozenRunMap
          key={definition.runId + ':' + definition.definitionDigest}
          model={frozen.model}
          work={work}
          error={error}
          loading={loading}
          onReviewEffect={onReviewEffect}
        />
      ) : (
        <p className={styles.unavailable} role="status">
          {t(frozen ? 'durable.lensGraphUnavailable' : 'durable.lensLoading')}
        </p>
      )}
    </section>
  )
}
