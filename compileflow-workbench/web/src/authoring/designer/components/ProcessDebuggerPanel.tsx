import {
  BugOutlined,
  ClockCircleOutlined,
  EyeOutlined,
  PlayCircleOutlined,
  PlusOutlined,
  ReloadOutlined,
  StepForwardOutlined,
} from '@ant-design/icons'
import {
  Alert,
  App,
  Button,
  Card,
  Collapse,
  Input,
  Segmented,
  Select,
  Space,
  Table,
  Tag,
  Tooltip,
} from 'antd'
import type { ColumnsType } from 'antd/es/table'
import type { TFunction } from 'i18next'
import React, {
  useCallback,
  useEffect,
  useId,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
} from 'react'
import { useTranslation } from 'react-i18next'

import {
  type Breakpoint,
  type ExecutionEvent,
  ExecutionState,
  type ProcessSimulationEngine,
  type SimulationEvent,
} from '@/authoring/designer/simulation/ProcessSimulationEngine'
import { formatSimulationError } from '@/authoring/designer/simulation/simulationErrors'
import { validateDesignerProcess } from '@/authoring/designer/validation/designerProcessValidation'
import { translateValidationIssue } from '@/authoring/designer/validation/topologyValidationI18n'
import { LocalizedModal as Modal } from '@/shared/components/LocalizedModal'
import { isStandaloneMode } from '@/shared/config/buildConfig'
import { toError } from '@/shared/errors'
import { usePaginationItemRender } from '@/shared/hooks/usePaginationItemRender'
import { formatTime } from '@/shared/i18n/dateTime'
import { generateProcessXml } from '@/shared/processes/serialization/flowXml'
import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'

import { EngineDebugSection } from './EngineDebugSection'

import './ProcessDebuggerPanel.css'

const { TextArea } = Input

type DebugMode = 'simulation' | 'engine'

interface ProcessDebuggerPanelProps {
  /** Process definition being debugged. */
  flowDefinition: UnifiedProcessDefinition

  /** In-browser simulation engine. */
  simulationEngine: ProcessSimulationEngine

  /** Highlights the current node on the canvas. */
  onHighlightNode?: (nodeId: string | null) => void

  /** Highlights the current connection on the canvas. */
  onHighlightConnection?: (connectionId: string | null) => void
}

interface SimulationDebuggerProps extends ProcessDebuggerPanelProps {
  initialVarsInput: string
  onInitialVarsInputChange: (value: string) => void
}

interface SimulationDebuggerState {
  executionState: ExecutionState
  breakpoints: Breakpoint[]
  variables: Record<string, unknown>
  events: ExecutionEvent[]
  currentNodeId: string | null
  start: () => Promise<void>
  initialVarsInvalid: boolean
  stepNext: () => Promise<void>
  continueExecution: () => Promise<void>
  reset: () => void
  addBreakpoint: (nodeId: string, condition: string) => void
  deleteBreakpoint: (id: string) => void
  toggleBreakpoint: (id: string) => void
}

interface SimulationEventSync {
  event: ExecutionEvent
  simulationEngine: ProcessSimulationEngine
  updateVariables: () => void
  setCurrentNodeId: (nodeId: string | null) => void
  setExecutionState: (state: ExecutionState) => void
  onHighlightNode?: (nodeId: string | null) => void
  onHighlightConnection?: (connectionId: string | null) => void
}

const stateConfigs = (t: TFunction): Record<ExecutionState, { color: string; label: string }> => ({
  ready: { color: 'default', label: t('designer.debug.state.ready') },
  running: { color: 'processing', label: t('designer.debug.state.running') },
  paused: { color: 'warning', label: t('designer.debug.state.paused') },
  traced: { color: 'warning', label: t('designer.debug.state.traced') },
  completed: { color: 'success', label: t('designer.debug.state.completed') },
  error: { color: 'error', label: t('designer.debug.state.error') },
})

const eventTypeConfigs = (t: TFunction): Record<string, { color: string; label: string }> => ({
  'node-enter': { color: 'blue', label: t('designer.debug.event.nodeEnter') },
  'node-exit': { color: 'cyan', label: t('designer.debug.event.nodeExit') },
  'edge-traverse': { color: 'green', label: t('designer.debug.event.edgeTraverse') },
  'variable-change': { color: 'purple', label: t('designer.debug.event.variableChange') },
  'breakpoint-hit': { color: 'orange', label: t('designer.debug.event.breakpointHit') },
  error: { color: 'red', label: t('designer.debug.event.error') },
})

function stateTag(state: ExecutionState, t: TFunction) {
  const config = stateConfigs(t)[state]
  return <Tag color={config.color}>{config.label}</Tag>
}

function eventTypeTag(type: string, t: TFunction) {
  const config = eventTypeConfigs(t)[type] || { color: 'default', label: type }
  return <Tag color={config.color}>{config.label}</Tag>
}

function eventDetails(record: ExecutionEvent, t: TFunction) {
  if (record.nodeId) return t('designer.debug.detail.node', { id: record.nodeId })
  if (record.connectionId) return t('designer.debug.detail.edge', { id: record.connectionId })
  if (record.variableName) return `${record.variableName} = ${JSON.stringify(record.variableValue)}`
  if (record.error) {
    return t('designer.debug.detail.error', {
      message: formatSimulationError(record.error, t),
    })
  }
  return '-'
}

function parseInitialVariables(source: string): Record<string, unknown> | null {
  try {
    const value: unknown = JSON.parse(source)
    if (typeof value === 'object' && value !== null && !Array.isArray(value)) {
      return value as Record<string, unknown>
    }
  } catch {
    // Keep incomplete JSON in the input so the author can correct it.
  }
  return null
}

function useSimulationInitialVariables(
  source: string,
  engine: ProcessSimulationEngine,
  documentId: string
) {
  const [requested, setRequested] = useState(false)
  const value = useMemo(() => parseInitialVariables(source), [source])
  useLayoutEffect(() => {
    setRequested(false)
  }, [documentId, engine])
  const readInput = useCallback(() => {
    setRequested(value === null)
    return value
  }, [value])
  return { readInput, initialVarsInvalid: requested && value === null }
}

function variablesFromEngine(simulationEngine: ProcessSimulationEngine) {
  return Object.fromEntries(simulationEngine.getContext().variables)
}

function syncSimulationEvent({
  event,
  simulationEngine,
  updateVariables,
  setCurrentNodeId,
  setExecutionState,
  onHighlightNode,
  onHighlightConnection,
}: SimulationEventSync) {
  if (event.type === 'node-enter') {
    setCurrentNodeId(event.nodeId || null)
    if (event.nodeId) onHighlightNode?.(event.nodeId)
  }
  if (event.type === 'edge-traverse' && event.connectionId) {
    onHighlightConnection?.(event.connectionId)
  }
  if (event.type === 'variable-change') updateVariables()
  setExecutionState(simulationEngine.getState())
}

function subscribeToSimulationEvents(
  engine: ProcessSimulationEngine,
  callback: (event: SimulationEvent) => void
) {
  let active = true
  const listener = (event: SimulationEvent) => {
    if (active) callback(event)
  }
  engine.on(listener)
  return () => {
    active = false
    engine.off(listener)
  }
}

function useSimulationBreakpointActions(
  nodes: UnifiedProcessDefinition['nodes'],
  simulationEngine: ProcessSimulationEngine,
  t: TFunction
) {
  const { message } = App.useApp()
  const addBreakpoint = useCallback(
    (nodeId: string, condition: string) => {
      const node = nodes.find((candidate) => candidate.id === nodeId)
      simulationEngine.addBreakpoint(nodeId, condition.trim() || undefined)
      message.success(t('designer.debug.sim.breakpointAdded', { name: node?.name || nodeId }))
    },
    [nodes, message, simulationEngine, t]
  )

  const deleteBreakpoint = useCallback(
    (id: string) => {
      simulationEngine.removeBreakpoint(id)
      message.success(t('designer.debug.sim.breakpointRemoved'))
    },
    [simulationEngine, message, t]
  )

  const toggleBreakpoint = useCallback(
    (id: string) => simulationEngine.toggleBreakpoint(id),
    [simulationEngine]
  )
  return { addBreakpoint, deleteBreakpoint, toggleBreakpoint }
}

function simulationValidationError(flow: UnifiedProcessDefinition, t: TFunction) {
  const issue = validateDesignerProcess(flow).issues.find((item) => item.level === 'error')
  if (!issue) return undefined
  return t('designer.debug.sim.invalidProcess', {
    reason: translateValidationIssue(issue, t).message,
  })
}

function useSimulationDebugger({
  flowDefinition,
  simulationEngine,
  onHighlightNode,
  onHighlightConnection,
  initialVarsInput,
  t,
}: SimulationDebuggerProps & { t: TFunction }): SimulationDebuggerState {
  const { message } = App.useApp()
  const [executionState, setExecutionState] = useState(ExecutionState.READY)
  const [breakpoints, setBreakpoints] = useState<Breakpoint[]>([])
  const [variables, setVariables] = useState<Record<string, unknown>>({})
  const [events, setEvents] = useState<ExecutionEvent[]>([])
  const [currentNodeId, setCurrentNodeId] = useState<string | null>(null)
  const { readInput, initialVarsInvalid } = useSimulationInitialVariables(
    initialVarsInput,
    simulationEngine,
    flowDefinition.id
  )
  const requestGeneration = useRef(0)
  const engineOwner = useRef({ engine: simulationEngine, documentId: flowDefinition.id })

  const updateVariables = useCallback(() => {
    setVariables(variablesFromEngine(simulationEngine))
  }, [simulationEngine])

  useLayoutEffect(() => {
    requestGeneration.current += 1
    if (engineOwner.current.engine !== simulationEngine) {
      engineOwner.current = { engine: simulationEngine, documentId: flowDefinition.id }
    }
    // The engine survives debugger remounts. Restore its run, while keeping a
    // previous document's engine isolated until its replacement is supplied.
    const ownsDocument = engineOwner.current.documentId === flowDefinition.id
    const context = ownsDocument ? simulationEngine.getContext() : undefined
    setEvents(ownsDocument ? simulationEngine.getEvents() : [])
    setCurrentNodeId(context?.currentNodeId ?? null)
    setVariables(context ? Object.fromEntries(context.variables) : {})
    setExecutionState(ownsDocument ? simulationEngine.getState() : ExecutionState.READY)
    setBreakpoints(ownsDocument ? simulationEngine.getBreakpoints() : [])
    return () => {
      requestGeneration.current += 1
    }
  }, [simulationEngine, flowDefinition.id])

  useLayoutEffect(() => {
    if (engineOwner.current.documentId !== flowDefinition.id) return
    return subscribeToSimulationEvents(simulationEngine, (event) => {
      if (event.type === 'breakpoints-change' || event.type === 'breakpoint-hit') {
        setBreakpoints(simulationEngine.getBreakpoints())
      }
      if (event.type === 'breakpoints-change') return
      setEvents((prev) => [...prev, event])
      syncSimulationEvent({
        event,
        simulationEngine,
        updateVariables,
        setCurrentNodeId,
        setExecutionState,
        onHighlightNode,
        onHighlightConnection,
      })
    })
  }, [simulationEngine, flowDefinition.id, onHighlightNode, onHighlightConnection, updateVariables])

  const start = useCallback(async () => {
    const initialVars = readInput()
    if (initialVars === null) return
    const generation = ++requestGeneration.current
    try {
      const invalid = simulationValidationError(flowDefinition, t)
      if (invalid) {
        message.error(invalid)
        return
      }
      setEvents([])
      setCurrentNodeId(null)
      const result = await simulationEngine.start(initialVars)
      if (generation !== requestGeneration.current) return
      setExecutionState(result.state)
      setVariables(result.finalVariables)
      if (result.error) {
        message.error(formatSimulationError(result.error, t))
        return
      }
      if (result.state === 'completed') {
        message.success(t('designer.debug.sim.runComplete'))
      }
    } catch (error) {
      if (generation !== requestGeneration.current) return
      message.error(
        t('designer.debug.sim.runFailed', {
          message: formatSimulationError(toError(error).message, t),
        })
      )
    }
  }, [readInput, flowDefinition, simulationEngine, message, t])

  const stepNext = useCallback(async () => {
    const generation = ++requestGeneration.current
    try {
      await simulationEngine.stepNext()
      if (generation !== requestGeneration.current) return
      setExecutionState(simulationEngine.getState())
      updateVariables()
    } catch (error) {
      if (generation !== requestGeneration.current) return
      message.error(formatSimulationError(toError(error).message, t))
    }
  }, [simulationEngine, t, updateVariables])

  const continueExecution = useCallback(async () => {
    const generation = ++requestGeneration.current
    try {
      await simulationEngine.continue()
      if (generation !== requestGeneration.current) return
      setExecutionState(simulationEngine.getState())
      updateVariables()
    } catch (error) {
      if (generation !== requestGeneration.current) return
      message.error(formatSimulationError(toError(error).message, t))
    }
  }, [simulationEngine, t, updateVariables])

  const reset = useCallback(() => {
    requestGeneration.current += 1
    simulationEngine.reset()
    setExecutionState(ExecutionState.READY)
    setEvents([])
    setCurrentNodeId(null)
    setVariables({})
    onHighlightNode?.(null)
    onHighlightConnection?.(null)
    message.info(t('designer.debug.sim.resetDone'))
  }, [simulationEngine, onHighlightNode, onHighlightConnection, t])

  const breakpointActions = useSimulationBreakpointActions(
    flowDefinition.nodes,
    simulationEngine,
    t
  )

  return {
    executionState,
    breakpoints,
    variables,
    events,
    currentNodeId,
    start,
    initialVarsInvalid,
    stepNext,
    continueExecution,
    reset,
    ...breakpointActions,
  }
}

function SimulationControlCard({
  state,
  initialVarsInput,
  onInitialVarsInputChange,
  t,
}: {
  state: SimulationDebuggerState
  initialVarsInput: string
  onInitialVarsInputChange: (value: string) => void
  t: TFunction
}) {
  const inputErrorId = useId()

  return (
    <Card
      size="small"
      title={
        <Space wrap size={4} className="debugger-card-title">
          <BugOutlined />
          <span>{t('designer.debug.sim.panelTitle')}</span>
          {stateTag(state.executionState, t)}
        </Space>
      }
    >
      <SimulationToolbar state={state} t={t} />
      <div className="debugger-vars-section">
        <div className="debugger-vars-label">{t('designer.debug.sim.initialVars')}</div>
        <TextArea
          aria-label={t('designer.debug.sim.initialVars')}
          status={state.initialVarsInvalid ? 'error' : undefined}
          aria-invalid={state.initialVarsInvalid}
          aria-describedby={state.initialVarsInvalid ? inputErrorId : undefined}
          value={initialVarsInput}
          onChange={(event) => onInitialVarsInputChange(event.target.value)}
          rows={4}
          placeholder='{"amount": 1500}'
          className="debugger-vars-textarea"
        />
        {state.initialVarsInvalid && (
          <Alert id={inputErrorId} type="error" showIcon title={t('exec.paramError')} />
        )}
      </div>
      {state.currentNodeId && (
        <div className="debugger-current-node">
          <strong>{t('designer.debug.sim.currentNode')}</strong>
          {state.currentNodeId}
        </div>
      )}
    </Card>
  )
}

function SimulationToolbar({ state, t }: { state: SimulationDebuggerState; t: TFunction }) {
  return (
    <Space wrap size={4} className="debugger-action-bar">
      <Tooltip title={t('designer.debug.sim.startTooltip')}>
        <Button
          type="primary"
          size="small"
          icon={<PlayCircleOutlined />}
          onClick={state.start}
          disabled={state.executionState === 'running' || state.executionState === 'paused'}
        >
          {t('designer.debug.sim.start')}
        </Button>
      </Tooltip>
      <Tooltip title={t('designer.debug.sim.stepTooltip')}>
        <Button
          size="small"
          icon={<StepForwardOutlined />}
          onClick={state.stepNext}
          disabled={state.executionState !== 'paused'}
        >
          {t('designer.debug.sim.step')}
        </Button>
      </Tooltip>
      <Tooltip title={t('designer.debug.sim.continueTooltip')}>
        <Button
          size="small"
          icon={<PlayCircleOutlined />}
          onClick={state.continueExecution}
          disabled={state.executionState !== 'paused'}
        >
          {t('designer.debug.sim.continue')}
        </Button>
      </Tooltip>
      <Tooltip title={t('designer.debug.sim.resetTooltip')}>
        <Button size="small" icon={<ReloadOutlined />} onClick={state.reset}>
          {t('designer.debug.sim.reset')}
        </Button>
      </Tooltip>
    </Space>
  )
}

function BreakpointDialog({
  flowDefinition,
  onClose,
  state,
  t,
}: {
  flowDefinition: UnifiedProcessDefinition
  onClose: () => void
  state: SimulationDebuggerState
  t: TFunction
}) {
  const [nodeId, setNodeId] = useState<string>()
  const [condition, setCondition] = useState('')
  const nodeOptions = useMemo(
    () =>
      flowDefinition.nodes.map((node) => ({
        label: `${node.name || node.id} (${node.type})`,
        value: node.id,
      })),
    [flowDefinition.nodes]
  )

  return (
    <Modal
      title={t('designer.debug.sim.addBreakpointTitle')}
      open
      okText={t('designer.debug.sim.add')}
      cancelText={t('common.cancel')}
      okButtonProps={{ disabled: !nodeId }}
      onCancel={onClose}
      onOk={() => {
        if (!nodeId) return
        state.addBreakpoint(nodeId, condition)
        onClose()
      }}
      destroyOnHidden
    >
      <Space vertical style={{ width: '100%', marginTop: 8 }} size="middle">
        <Select
          aria-label={t('designer.debug.sim.selectBreakpointNode')}
          style={{ width: '100%' }}
          placeholder={t('designer.debug.sim.selectBreakpointNode')}
          options={nodeOptions}
          value={nodeId}
          showSearch
          filterOption={(input, option) =>
            String(option?.label).toLowerCase().includes(input.toLowerCase())
          }
          onChange={setNodeId}
        />
        <Input
          data-testid="breakpoint-condition-input"
          placeholder={t('designer.debug.sim.breakpointConditionPh')}
          aria-label={t('designer.debug.sim.breakpointCondition')}
          allowClear
          value={condition}
          onChange={(event) => setCondition(event.target.value)}
        />
      </Space>
    </Modal>
  )
}

function useBreakpointColumns(state: SimulationDebuggerState, t: TFunction) {
  return useMemo<ColumnsType<Breakpoint>>(
    () => [
      { title: t('designer.debug.col.nodeId'), dataIndex: 'nodeId', key: 'nodeId' },
      {
        title: t('designer.debug.col.condition'),
        dataIndex: 'condition',
        key: 'condition',
        ellipsis: true,
        render: (value?: string) => value || t('designer.debug.sim.breakpointUnconditional'),
      },
      {
        title: t('designer.debug.col.status'),
        dataIndex: 'enabled',
        key: 'enabled',
        render: (enabled) => (
          <Tag color={enabled ? 'success' : 'default'}>
            {enabled ? t('designer.debug.enabled') : t('designer.debug.disabled')}
          </Tag>
        ),
      },
      {
        title: t('designer.debug.col.hitCount'),
        dataIndex: 'hitCount',
        key: 'hitCount',
        width: 72,
      },
      {
        title: t('designer.debug.col.actions'),
        key: 'actions',
        render: (_, record) => (
          <Space size="small">
            <Button type="link" size="small" onClick={() => state.toggleBreakpoint(record.id)}>
              {record.enabled ? t('designer.debug.disabled') : t('designer.debug.enabled')}
            </Button>
            <Button
              type="link"
              size="small"
              danger
              onClick={() => state.deleteBreakpoint(record.id)}
            >
              {t('common.delete')}
            </Button>
          </Space>
        ),
      },
    ],
    [state, t]
  )
}

type SimulationEventRow = ExecutionEvent & { sequence: number }

function useEventColumns(t: TFunction) {
  return useMemo<ColumnsType<SimulationEventRow>>(
    () => [
      {
        title: t('designer.debug.col.time'),
        dataIndex: 'timestamp',
        key: 'timestamp',
        width: 100,
        render: formatTime,
      },
      {
        title: t('designer.debug.col.type'),
        dataIndex: 'type',
        key: 'type',
        width: 100,
        render: (type) => eventTypeTag(String(type), t),
      },
      {
        title: t('designer.debug.col.details'),
        key: 'details',
        render: (_, record) => eventDetails(record, t),
      },
    ],
    [t]
  )
}

function DebuggerCollapse({
  flowDefinition,
  state,
  t,
}: {
  flowDefinition: UnifiedProcessDefinition
  state: SimulationDebuggerState
  t: TFunction
}) {
  const paginationItemRender = usePaginationItemRender()
  const [breakpointDialogOpen, setBreakpointDialogOpen] = useState(false)
  const breakpointColumns = useBreakpointColumns(state, t)
  const eventColumns = useEventColumns(t)
  // Simulation events are append-only within one run. Assign the display sequence
  // before pagination, so equal timestamps and page-local indices cannot collide.
  const eventRows = useMemo(
    () => state.events.map((event, index) => ({ ...event, sequence: index + 1 })),
    [state.events]
  )

  return (
    <>
      <Collapse
        defaultActiveKey={['breakpoints', 'variables']}
        style={{ marginTop: 16 }}
        items={[
          {
            key: 'breakpoints',
            label: (
              <Space>
                <span>{t('designer.debug.sim.breakpoints')}</span>
                <Tag>{state.breakpoints.length}</Tag>
              </Space>
            ),
            extra: (
              <Button
                type="link"
                size="small"
                icon={<PlusOutlined />}
                onClick={(event) => {
                  event.stopPropagation()
                  setBreakpointDialogOpen(true)
                }}
              >
                {t('designer.debug.sim.add')}
              </Button>
            ),
            children: (
              <Table
                dataSource={state.breakpoints}
                columns={breakpointColumns}
                rowKey="id"
                size="small"
                pagination={false}
              />
            ),
          },
          {
            key: 'variables',
            label: (
              <Space>
                <EyeOutlined />
                <span>{t('designer.debug.sim.variables')}</span>
                <Tag>{Object.keys(state.variables).length}</Tag>
              </Space>
            ),
            children: <DebuggerVariables variables={state.variables} t={t} />,
          },
          {
            key: 'events',
            label: (
              <Space>
                <ClockCircleOutlined />
                <span>{t('designer.debug.sim.eventLog')}</span>
                <Tag>{state.events.length}</Tag>
              </Space>
            ),
            children: (
              <Table
                dataSource={eventRows}
                columns={eventColumns}
                rowKey="sequence"
                size="small"
                pagination={{
                  pageSize: 10,
                  showSizeChanger: false,
                  itemRender: paginationItemRender,
                }}
                scroll={{ y: 300 }}
              />
            ),
          },
        ]}
      />
      {breakpointDialogOpen && (
        <BreakpointDialog
          flowDefinition={flowDefinition}
          onClose={() => setBreakpointDialogOpen(false)}
          state={state}
          t={t}
        />
      )}
    </>
  )
}

function DebuggerVariables({ variables, t }: { variables: Record<string, unknown>; t: TFunction }) {
  const entries = Object.entries(variables)
  return (
    <div className="variables-viewer">
      {entries.map(([key, value]) => (
        <div key={key} className="variable-item">
          <div className="variable-name">{key}</div>
          <div className="variable-value">{JSON.stringify(value, null, 2)}</div>
        </div>
      ))}
      {entries.length === 0 && (
        <div className="debugger-empty-variables">{t('designer.debug.sim.noVariables')}</div>
      )}
    </div>
  )
}

function SimulationDebugger(props: SimulationDebuggerProps & { t: TFunction }) {
  const state = useSimulationDebugger(props)
  const services = state.events
    .filter((event) => event.serviceTrace)
    .map((event) => event.nodeId)
    .join(', ')
  return (
    <>
      <Alert
        type="warning"
        showIcon
        banner
        className="flow-debugger-simulation-banner"
        title={
          services
            ? props.t('designer.debug.sim.serviceTraceOnly', { nodes: services })
            : props.t('designer.debug.simulationBanner')
        }
      />
      <SimulationControlCard
        state={state}
        initialVarsInput={props.initialVarsInput}
        onInitialVarsInputChange={props.onInitialVarsInputChange}
        t={props.t}
      />
      <DebuggerCollapse flowDefinition={props.flowDefinition} state={state} t={props.t} />
    </>
  )
}

const ProcessDebuggerPanel = React.memo(function ProcessDebuggerPanel({
  flowDefinition,
  simulationEngine,
  onHighlightNode,
  onHighlightConnection,
}: ProcessDebuggerPanelProps) {
  const { t } = useTranslation()
  const [debugMode, setDebugMode] = useState<DebugMode>('simulation')
  const [initialVarsInput, setInitialVarsInput] = useState('{}')

  useEffect(() => {
    setInitialVarsInput('{}')
  }, [flowDefinition.id])
  const previewXml = useMemo(() => {
    if (debugMode !== 'engine') return undefined
    try {
      return generateProcessXml(flowDefinition)
    } catch {
      return undefined
    }
  }, [debugMode, flowDefinition])

  return (
    <div className="flow-debugger-panel">
      {!isStandaloneMode() && (
        <div className="flow-debugger-mode-switch">
          <Segmented<DebugMode>
            size="small"
            value={debugMode}
            onChange={setDebugMode}
            options={[
              { label: t('designer.debug.modeSimulation'), value: 'simulation' },
              { label: t('designer.debug.modeEngine'), value: 'engine' },
            ]}
          />
        </div>
      )}

      {debugMode === 'engine' && !isStandaloneMode() ? (
        <EngineDebugSection
          processCode={flowDefinition.code}
          modelType={flowDefinition.type}
          flowXml={previewXml}
          paramsJson={initialVarsInput}
          onParamsJsonChange={setInitialVarsInput}
        />
      ) : (
        <SimulationDebugger
          flowDefinition={flowDefinition}
          simulationEngine={simulationEngine}
          onHighlightNode={onHighlightNode}
          onHighlightConnection={onHighlightConnection}
          initialVarsInput={initialVarsInput}
          onInitialVarsInputChange={setInitialVarsInput}
          t={t}
        />
      )}
    </div>
  )
})

ProcessDebuggerPanel.displayName = 'ProcessDebuggerPanel'

export default ProcessDebuggerPanel
