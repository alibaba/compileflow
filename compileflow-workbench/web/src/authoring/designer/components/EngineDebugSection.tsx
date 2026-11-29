import { CloudServerOutlined, PlayCircleOutlined, ReloadOutlined } from '@ant-design/icons'
import { Alert, App, Button, Card, Input, Space, Tag } from 'antd'
import { useCallback, useEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'

import { executePreview } from '@/shared/api/execution'
import { requireObjectJson } from '@/shared/api/executionJson'
import { DurablePreviewSection } from '@/shared/components/DurablePreviewSection'
import { isOperateMockMode } from '@/shared/config/buildConfig'
import type { PreviewExecutionDocument } from '@/shared/contracts/executionContract'
import type { ProcessModelType } from '@/shared/contracts/processContract'
import { toError } from '@/shared/errors'
import { useExecutionCapabilities } from '@/shared/hooks/useExecutionCapabilities'
import { formatTime } from '@/shared/i18n/dateTime'

import './EngineDebugSection.css'

const { TextArea } = Input

export interface EngineDebugSectionProps {
  /** Business flow code passed to the active execution backend. */
  processCode: string | undefined
  modelType: ProcessModelType | undefined
  flowXml: string | undefined
  paramsJson: string
  onParamsJsonChange: (value: string) => void
}

interface EngineLogEntry {
  key: string
  level: 'info' | 'success' | 'error'
  message: string
  at: number
}

interface PreviewAvailabilityBannerProps {
  previewEnabled: boolean
  mockPreview: boolean
}

interface EngineDebugCardProps {
  previewEnabled: boolean
  mockPreview: boolean
  executing: boolean
  processCode: string | undefined
  modelType: ProcessModelType | undefined
  flowXml: string | undefined
  lastResult: PreviewExecutionDocument | null
  paramsJson: string
  onExecute: () => void
  onParamsJsonChange: (value: string) => void
  onRefreshCapabilities: () => void
  onReset: () => void
}

const createLogEntry = (
  level: EngineLogEntry['level'],
  text: string,
  index: number
): EngineLogEntry => ({
  key: `${Date.now()}-${index}`,
  level,
  message: text,
  at: Date.now(),
})

function PreviewAvailabilityBanner({
  previewEnabled,
  mockPreview,
}: PreviewAvailabilityBannerProps) {
  const { t } = useTranslation()

  return (
    <Alert
      type={previewEnabled ? 'info' : 'warning'}
      showIcon
      banner
      className="engine-debug-banner"
      title={
        previewEnabled
          ? t(mockPreview ? 'designer.debug.engineMockBanner' : 'designer.debug.engineBanner')
          : t('designer.debug.engineUnavailable')
      }
    />
  )
}

function EngineDebugCard({
  previewEnabled,
  mockPreview,
  executing,
  processCode,
  modelType,
  flowXml,
  lastResult,
  paramsJson,
  onExecute,
  onParamsJsonChange,
  onRefreshCapabilities,
  onReset,
}: EngineDebugCardProps) {
  const { t } = useTranslation()

  return (
    <Card
      size="small"
      title={
        <Space>
          <CloudServerOutlined />
          <span>{t('designer.debug.engineTitle')}</span>
          <Tag color={previewEnabled ? 'processing' : 'default'}>
            {previewEnabled
              ? t('designer.debug.enginePreviewEnabled')
              : t('designer.debug.enginePreviewDisabled')}
          </Tag>
        </Space>
      }
      extra={
        <Space>
          <Button size="small" onClick={onRefreshCapabilities}>
            {t('designer.debug.engineRefreshCapabilities')}
          </Button>
          <Button
            type="primary"
            size="small"
            icon={<PlayCircleOutlined />}
            loading={executing}
            disabled={!previewEnabled || !processCode || !modelType || !flowXml}
            onClick={onExecute}
          >
            {t('designer.debug.engineRun')}
          </Button>
          <Button size="small" icon={<ReloadOutlined />} onClick={onReset}>
            {t('designer.debug.engineReset')}
          </Button>
        </Space>
      }
    >
      {!mockPreview && (
        <Alert
          type="warning"
          showIcon
          title={t('designer.debug.engineExecutionWarningTitle')}
          description={t('designer.debug.engineExecutionWarning')}
          className="engine-debug-banner"
        />
      )}

      <div className="engine-debug-code">
        <span className="engine-debug-code-label">{t('designer.debug.engineProcessCode')}</span>
        <code>{processCode ?? '—'}</code>
      </div>

      <div className="debugger-vars-section">
        <div className="debugger-vars-label">{t('designer.debug.engineParams')}</div>
        <TextArea
          value={paramsJson}
          onChange={(event) => onParamsJsonChange(event.target.value)}
          rows={4}
          placeholder='{"amount": 1500}'
          className="debugger-vars-textarea"
        />
      </div>

      {lastResult && <pre className="engine-debug-result">{lastResult.json}</pre>}
    </Card>
  )
}

function EngineDebugLog({ logs }: { logs: EngineLogEntry[] }) {
  if (logs.length === 0) return null

  return (
    <div className="engine-debug-log">
      {logs.map((entry) => (
        <div
          key={entry.key}
          className={`engine-debug-log-line engine-debug-log-line--${entry.level}`}
        >
          <span className="engine-debug-log-time">{formatTime(entry.at)}</span>
          <span>{entry.message}</span>
        </div>
      ))}
    </div>
  )
}

interface ProcessEngineDebugSectionProps extends EngineDebugSectionProps {
  previewEnabled: boolean
  onRefreshCapabilities: () => void
}

function ProcessEngineDebugSection({
  processCode,
  modelType,
  flowXml,
  paramsJson,
  onParamsJsonChange,
  previewEnabled,
  onRefreshCapabilities,
}: ProcessEngineDebugSectionProps) {
  const { message } = App.useApp()
  const { t } = useTranslation()
  const mockPreview = isOperateMockMode()
  const [executing, setExecuting] = useState(false)
  const [lastResult, setLastResult] = useState<PreviewExecutionDocument | null>(null)
  const [logs, setLogs] = useState<EngineLogEntry[]>([])
  const executionGeneration = useRef(0)
  const executionInFlight = useRef(false)

  const appendLog = useCallback((level: EngineLogEntry['level'], text: string) => {
    setLogs((prev) => [...prev, createLogEntry(level, text, prev.length)])
  }, [])

  useEffect(() => {
    executionGeneration.current += 1
    executionInFlight.current = false
    setExecuting(false)
    setLastResult(null)
    setLogs([])
    return () => {
      executionGeneration.current += 1
    }
  }, [modelType, flowXml, processCode])

  const handleExecute = useCallback(async () => {
    if (executionInFlight.current) return
    if (!processCode?.trim()) {
      message.warning(t('designer.debug.engineMissingCode'))
      return
    }

    let params: string
    try {
      params = requireObjectJson(paramsJson || '{}')
    } catch {
      message.error(t('designer.debug.engineInvalidParams'))
      return
    }

    const generation = ++executionGeneration.current
    executionInFlight.current = true
    setExecuting(true)
    setLastResult(null)
    appendLog('info', t('designer.debug.engineStart', { code: processCode }))

    try {
      if (!modelType || !flowXml?.trim()) {
        message.warning(t('designer.debug.engineMissingCode'))
        return
      }
      const response = await executePreview({
        code: processCode.trim(),
        modelType: modelType,
        xml: flowXml,
        paramsJson: params,
      })
      if (generation !== executionGeneration.current) return
      setLastResult(response)
      if (response.success) {
        const summary = response.reachedTrigger
          ? t('exec.reachedTrigger')
          : t('designer.debug.engineSuccess')
        appendLog('success', summary)
        appendLog('info', `traceId: ${response.traceId}`)
        message.success(summary)
      } else {
        appendLog('error', response.error)
        message.error(response.error)
      }
    } catch (error) {
      if (generation !== executionGeneration.current) return
      const msg = toError(error, t('designer.debug.engineFailed')).message
      appendLog('error', msg)
      message.error(msg)
    } finally {
      if (generation === executionGeneration.current) {
        executionInFlight.current = false
        setExecuting(false)
      }
    }
  }, [appendLog, processCode, modelType, flowXml, paramsJson, t])

  const handleReset = useCallback(() => {
    executionGeneration.current += 1
    executionInFlight.current = false
    setExecuting(false)
    setLastResult(null)
    setLogs([])
  }, [])

  return (
    <div className="engine-debug-section">
      <PreviewAvailabilityBanner previewEnabled={previewEnabled} mockPreview={mockPreview} />
      <EngineDebugCard
        previewEnabled={previewEnabled}
        mockPreview={mockPreview}
        executing={executing}
        processCode={processCode}
        modelType={modelType}
        flowXml={flowXml}
        lastResult={lastResult}
        paramsJson={paramsJson}
        onExecute={() => void handleExecute()}
        onParamsJsonChange={onParamsJsonChange}
        onRefreshCapabilities={onRefreshCapabilities}
        onReset={handleReset}
      />
      <EngineDebugLog logs={logs} />
    </div>
  )
}

export function EngineDebugSection(props: EngineDebugSectionProps) {
  const { capabilities, error, refresh } = useExecutionCapabilities()
  const { t } = useTranslation()
  if (error)
    return (
      <Alert
        type="error"
        title={error.message}
        action={<Button onClick={() => void refresh()}>{t('common.retry')}</Button>}
      />
    )
  if (!capabilities) return <Alert type="info" title={t('durable.loadingCapabilities')} />
  if (capabilities.target === 'DURABLE')
    return <DurablePreviewSection {...props} capabilities={capabilities} />
  return (
    <ProcessEngineDebugSection
      {...props}
      previewEnabled={capabilities.previewEnabled}
      onRefreshCapabilities={() => void refresh()}
    />
  )
}
