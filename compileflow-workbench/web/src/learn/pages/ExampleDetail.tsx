import {
  ArrowLeftOutlined,
  CheckCircleOutlined,
  ClockCircleOutlined,
  CloseCircleOutlined,
  DownloadOutlined,
  EditOutlined,
  PlayCircleOutlined,
} from '@ant-design/icons'
import { Alert, App, Button, Empty, Input, Space, Tabs, Typography } from 'antd'
import { isAxiosError } from 'axios'
import type { RefObject } from 'react'
import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useLocation, useNavigate, useParams } from 'react-router-dom'

import { getAllExamples, getExample } from '@/shared/api/examples'
import { requireObjectJson } from '@/shared/api/executionJson'
import CodeBlock from '@/shared/components/CodeBlock'
import { DurablePreviewSection } from '@/shared/components/DurablePreviewSection'
import ExampleNavigation from '@/shared/components/ExampleNavigation'
import MarkdownRenderer from '@/shared/components/MarkdownRenderer'
import { modelTypeToTagKind, levelToTagKind, SemanticTag } from '@/shared/components/page'
import ExampleDetailSkeleton from '@/shared/components/skeletons/ExampleDetailSkeleton'
import TableOfContents from '@/shared/components/TableOfContents'
import { isStandaloneMode } from '@/shared/config/buildConfig'
import type { Example } from '@/shared/contracts'
import type { PreviewExecutionDocument } from '@/shared/contracts/executionContract'
import { toError } from '@/shared/errors'
import { localizeExample } from '@/shared/examples/localizeExample'
import { useExecutionCapabilities } from '@/shared/hooks/useExecutionCapabilities'
import { usePageTitle } from '@/shared/hooks/usePageTitle'
import { useProcessPreview } from '@/shared/hooks/useProcessPreview'
import { createLogger } from '@/shared/logging/logger'
import { openDesignerFromExample } from '@/shared/navigation/designerNavigation'
import { createLearnExamplesPath } from '@/shared/navigation/routes'

import DifficultyRating from '../components/DifficultyRating'
import ExampleActions from '../components/ExampleActions'
import { LearningProgressCard } from '../components/LearningProgressCard'
import RelatedExamples from '../components/RelatedExamples'
import { useLearningProgress } from '../hooks/useLearningProgress'
import {
  getCategoryLabel,
  getExampleDuration,
  getLevelLabel,
} from '../presentation/exampleMetadata'
import {
  exampleXmlFilename,
  localJavaGuide,
  type LocalJavaGuide,
} from '../presentation/localJavaGuide'

import styles from './ExampleDetail.module.css'

const { Paragraph, Text, Title } = Typography
const { TextArea } = Input
const logger = createLogger('ExampleDetail')

type ExampleLoadError = 'error.exampleNotFound' | 'error.networkError'

interface ExampleDataState {
  allExamples: Example[] | null
  error: ExampleLoadError | null
  example: Example | null
  loading: boolean
  retry: () => void
}

type ExampleLoadResult = {
  id: string
  attempt: number
  example: Example | null
  error: ExampleLoadError | null
}

function hasExampleSource(example: Example | null): boolean {
  return Boolean(example?.code?.trim())
}

interface ExecutionState {
  executing: boolean
  executionParams: string
  executionResult: PreviewExecutionDocument | null
  onExecute: () => Promise<void>
  setExecutionParams: (value: string) => void
}

function exampleLoadError(error: unknown): ExampleLoadError {
  const isMissingBuiltInExample = toError(error).message.startsWith('Example not found:')
  const isMissingRemoteExample = isAxiosError(error) && error.response?.status === 404

  return isMissingBuiltInExample || isMissingRemoteExample
    ? 'error.exampleNotFound'
    : 'error.networkError'
}

function downloadExampleXml(example: Example): void {
  if (!hasExampleSource(example)) return

  const blob = new Blob([example.code], { type: 'application/xml' })
  const url = URL.createObjectURL(blob)
  const anchor = document.createElement('a')
  anchor.href = url
  anchor.download = exampleXmlFilename(example)
  anchor.click()
  URL.revokeObjectURL(url)
}

function getExamplesPath(state: unknown): string {
  const defaultPath = createLearnExamplesPath()
  if (!state || typeof state !== 'object') return defaultPath
  const examplesPath = Reflect.get(state, 'examplesPath')
  return typeof examplesPath === 'string' &&
    (examplesPath === defaultPath || examplesPath.startsWith(`${defaultPath}?`))
    ? examplesPath
    : defaultPath
}

function useExampleData(exampleId: string | undefined): ExampleDataState {
  const catalogRequestRef = useRef(0)
  const loadRequestRef = useRef(0)
  const [allExamples, setAllExamples] = useState<Example[] | null>(null)
  const [detail, setDetail] = useState<ExampleLoadResult | null>(null)
  const [attempt, setAttempt] = useState(0)
  const retry = useCallback(() => setAttempt((value) => value + 1), [])

  const loadAllExamples = useCallback(async () => {
    const requestId = ++catalogRequestRef.current
    try {
      const data = await getAllExamples()
      if (requestId !== catalogRequestRef.current) return
      setAllExamples(data)
    } catch (error) {
      if (requestId !== catalogRequestRef.current) return
      setAllExamples(null)
      logger.error('Failed to load example catalog', toError(error))
    }
  }, [])

  const loadExample = useCallback(async (id: string, requestedAttempt: number) => {
    const requestId = ++loadRequestRef.current
    setDetail(null)
    try {
      const loadedExample = await getExample(id)
      if (requestId !== loadRequestRef.current) return
      if (loadedExample.id !== id) throw new Error('Example response identity mismatch')
      setDetail({ id, attempt: requestedAttempt, example: loadedExample, error: null })
    } catch (error) {
      if (requestId !== loadRequestRef.current) return
      setDetail({ id, attempt: requestedAttempt, example: null, error: exampleLoadError(error) })
      logger.error('Failed to load example', toError(error), { exampleId: id })
    }
  }, [])

  useEffect(() => {
    void loadAllExamples()
    return () => {
      catalogRequestRef.current += 1
    }
  }, [loadAllExamples])

  useEffect(() => {
    if (!exampleId) return
    void loadExample(exampleId, attempt)
    return () => {
      loadRequestRef.current += 1
    }
  }, [exampleId, attempt, loadExample])

  // A route change or retry must not render the previous request's error or data.
  const current = detail && detail.id === exampleId && detail.attempt === attempt ? detail : null
  return {
    allExamples,
    error: exampleId ? (current?.error ?? null) : 'error.exampleNotFound',
    example: current?.example ?? null,
    loading: Boolean(exampleId && !current),
    retry,
  }
}

function useExampleExecution(example: Example | null, enabled: boolean): ExecutionState {
  const { message } = App.useApp()
  const { t } = useTranslation()
  const { executing, startPreview } = useProcessPreview()
  const [executionParams, setExecutionParams] = useState('{}')
  const [executionResult, setExecutionResult] = useState<PreviewExecutionDocument | null>(null)
  const executionRequestRef = useRef(0)
  useLayoutEffect(() => {
    executionRequestRef.current += 1
    setExecutionParams('{}')
    setExecutionResult(null)

    return () => {
      executionRequestRef.current += 1
    }
  }, [example?.id])

  const onExecute = useCallback(async () => {
    if (!enabled) return
    if (!example || !hasExampleSource(example)) {
      message.error(t('exec.noCode'))
      return
    }

    let params: string
    try {
      params = requireObjectJson(executionParams.trim() ? executionParams : '{}')
    } catch {
      message.error(t('exec.paramError'))
      return
    }

    const request = startPreview({
      code: example.id,
      modelType: example.modelType,
      xml: example.code,
      paramsJson: params,
    })
    if (!request) return
    const requestId = ++executionRequestRef.current
    setExecutionResult(null)
    try {
      const result = await request
      if (requestId !== executionRequestRef.current) return
      setExecutionResult(result)
      if (result.success) {
        message.success(t('exec.success'))
      } else {
        message.error(`${t('exec.failed')}: ${result.message}`)
      }
    } catch (error) {
      if (requestId !== executionRequestRef.current) return
      message.error(t('exec.error', { error: toError(error).message }))
    }
  }, [enabled, example, executionParams, message, startPreview, t])

  return {
    executing: enabled && executing,
    executionParams,
    executionResult,
    onExecute,
    setExecutionParams,
  }
}

function ExampleDetailError({
  description,
  onBack,
  onRetry,
}: {
  description: string
  onBack: () => void
  onRetry?: () => void
}) {
  const { t } = useTranslation()

  return (
    <Alert
      title={t('error.loadFailed')}
      description={description}
      type="error"
      showIcon
      action={
        <Space wrap>
          {onRetry && (
            <Button type="primary" onClick={onRetry}>
              {t('common.retry')}
            </Button>
          )}
          <Button onClick={onBack}>{t('detail.back')}</Button>
        </Space>
      }
    />
  )
}

function ExampleHeader({ example }: { example: Example }) {
  const { t } = useTranslation()

  return (
    <header className={styles.headerSection}>
      <div className={styles.tagRow}>
        <SemanticTag kind={levelToTagKind(example.level)}>
          {getLevelLabel(example.level, t)}
        </SemanticTag>
        <SemanticTag kind="default">{getCategoryLabel(example.category, t)}</SemanticTag>
        {example.modelType && (
          <SemanticTag kind={modelTypeToTagKind(example.modelType)}>
            {example.modelType}
          </SemanticTag>
        )}
      </div>

      <Title level={1} className={styles.pageTitle}>
        {example.name}
      </Title>
      <Paragraph className={styles.description}>{example.description}</Paragraph>

      <div className={styles.metaRow}>
        <span className={styles.metaItem}>
          <ClockCircleOutlined className={styles.clockIcon} />
          {getExampleDuration(example.duration, t)}
        </span>
        <span className={styles.metaSeparator}>|</span>
        <DifficultyRating
          className={styles.difficultyRate}
          value={example.difficulty}
          label={t('detail.difficultyValue', { value: example.difficulty })}
        />
      </div>

      {example.tags.length > 0 && (
        <div className={styles.contentTags}>
          {example.tags.map((tag) => (
            <SemanticTag key={tag} kind="default">
              {tag}
            </SemanticTag>
          ))}
        </div>
      )}
    </header>
  )
}

function ConceptList({
  className,
  items,
  title,
  titleClassName,
}: {
  className: string
  items?: string[]
  title: string
  titleClassName: string
}) {
  if (!items?.length) return null

  return (
    <div className={className}>
      <Title level={2} className={titleClassName}>
        {title}
      </Title>
      <ul className={styles.conceptList}>
        {items.map((item) => (
          <li key={item}>{item}</li>
        ))}
      </ul>
    </div>
  )
}

function OverviewTab({ example }: { example: Example }) {
  const { t } = useTranslation()

  return (
    <>
      {example.overview && <MarkdownRenderer content={example.overview} />}
      <ConceptList
        className={styles.conceptBox}
        items={example.whatYouWillLearn}
        title={t('detail.whatYouWillLearn')}
        titleClassName={styles.conceptTitle}
      />
      <ConceptList
        className={styles.keyConceptBox}
        items={example.keyConcepts}
        title={t('detail.keyConcepts')}
        titleClassName={styles.keyConceptTitle}
      />
      {example.explanation && (
        <section>
          <Title level={2}>{t('detail.explanation')}</Title>
          <MarkdownRenderer content={example.explanation} />
        </section>
      )}
      {example.nextSteps && (
        <section>
          <Title level={2}>{t('detail.nextSteps')}</Title>
          <MarkdownRenderer content={example.nextSteps} />
        </section>
      )}
    </>
  )
}

function CodeTab({ example }: { example: Example }) {
  const { t } = useTranslation()

  if (!hasExampleSource(example)) {
    return <Empty description={t('detail.noCode')} />
  }

  return (
    <CodeBlock
      code={example.code}
      language="xml"
      filename={exampleXmlFilename(example)}
      showLineNumbers
    />
  )
}

function LocalJavaTab({ guide }: { guide: LocalJavaGuide }) {
  const { t } = useTranslation()
  return (
    <>
      <Paragraph>
        {t('standalone.javaSetup')}{' '}
        <Typography.Link
          href="https://github.com/alibaba/compileflow"
          target="_blank"
          rel="noopener noreferrer"
        >
          {t('standalone.javaSource')}
        </Typography.Link>
      </Paragraph>
      <Paragraph>{t('standalone.javaDownload')}</Paragraph>
      <section className={styles.conceptBox}>
        <Title level={2} className={styles.conceptTitle}>
          {t('standalone.javaCheck')}
        </Title>
        <Paragraph>{t('standalone.javaTrust')}</Paragraph>
        <CodeBlock
          code={guide.check}
          language="bash"
          copyLabel={t('standalone.copyCheck')}
          showLineNumbers={false}
          downloadable={false}
        />
      </section>
      <section className={styles.conceptBox}>
        <Title level={2} className={styles.conceptTitle}>
          {t('standalone.javaRun')}
        </Title>
        <Paragraph>{t('standalone.javaRunHint')}</Paragraph>
        <CodeBlock
          code={guide.run}
          language="bash"
          copyLabel={t('standalone.copyRun')}
          showLineNumbers={false}
          downloadable={false}
        />
      </section>
      <section className={styles.conceptBox}>
        <Title level={2} className={styles.conceptTitle}>
          {t('standalone.javaExpected')}
        </Title>
        <pre className={styles.execPre}>{guide.expected}</pre>
        {guide.expected === '{}' && <Paragraph>{t('standalone.javaNoReturns')}</Paragraph>}
      </section>
    </>
  )
}

function ExecuteTab({
  example,
  execution,
  capabilityState,
  hasParallelBranches,
}: {
  example: Example
  execution: ExecutionState
  capabilityState: ReturnType<typeof useExecutionCapabilities>
  hasParallelBranches?: boolean
}) {
  const { t } = useTranslation()
  const { capabilities, error, refresh } = capabilityState
  const navigate = useNavigate()

  if (!hasExampleSource(example)) return <Empty description={t('detail.noCode')} />

  if (isStandaloneMode()) {
    return (
      <Space vertical size="large" className={styles.execTabContent}>
        <Alert
          type="info"
          title={t('standalone.simulationTitle')}
          description={t(
            hasParallelBranches
              ? 'standalone.javaSimulationLimit'
              : 'standalone.simulationDescription'
          )}
          showIcon
        />
        <Button
          type="primary"
          onClick={() =>
            openDesignerFromExample(navigate, {
              modelType: example.modelType,
              exampleId: example.id,
            })
          }
        >
          {t('detail.openInDesigner')}
        </Button>
      </Space>
    )
  }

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
    return (
      <DurablePreviewSection
        capabilities={capabilities}
        processCode={example.id}
        modelType={example.modelType}
        flowXml={example.code}
        paramsJson={execution.executionParams}
        onParamsJsonChange={execution.setExecutionParams}
      />
    )

  return (
    <Space vertical size="large" className={styles.execTabContent}>
      <Alert
        title={t(capabilities.previewEnabled ? 'exec.title' : 'designer.debug.engineUnavailable')}
        description={capabilities.previewEnabled ? t('exec.desc') : undefined}
        action={
          !capabilities.previewEnabled && (
            <Button onClick={() => void refresh()}>{t('common.retry')}</Button>
          )
        }
        type="warning"
        showIcon
        className={styles.execAlert}
      />
      {execution.executing && <Alert type="info" showIcon title={t('exec.previewPending')} />}
      <div>
        <Title level={2}>{t('exec.params')}</Title>
        <TextArea
          aria-label={t('exec.params')}
          rows={6}
          value={execution.executionParams}
          onChange={(event) => execution.setExecutionParams(event.target.value)}
          placeholder={t('exec.paramsPlaceholder')}
          className={styles.execTextarea}
        />
      </div>
      <Button
        type="primary"
        size="large"
        icon={<PlayCircleOutlined />}
        loading={execution.executing}
        disabled={!capabilities.previewEnabled || execution.executing}
        onClick={execution.onExecute}
        block
        className={styles.execButton}
      >
        {execution.executing ? t('exec.executing') : t('exec.execute')}
      </Button>
      {execution.executionResult && <ExecutionResult result={execution.executionResult} />}
    </Space>
  )
}

function ExecutionResult({ result }: { result: PreviewExecutionDocument }) {
  const { t } = useTranslation()
  return (
    <div className={`${styles.execResultBlock} ${result.success ? styles.success : styles.error}`}>
      <div className={styles.execResultHeader}>
        {result.success ? (
          <>
            <CheckCircleOutlined className={styles.resultIconSuccess} />
            <Text strong>{t(result.reachedTrigger ? 'exec.reachedTrigger' : 'exec.success')}</Text>
          </>
        ) : (
          <>
            <CloseCircleOutlined className={styles.resultIconError} />
            <Text strong>{t('exec.failed')}</Text>
          </>
        )}
      </div>
      <Paragraph type="secondary">{result.message}</Paragraph>
      <pre className={styles.execPre}>{result.json}</pre>
    </div>
  )
}

// The public documentation site renders the same canonical en/zh Markdown trees.
function resolveExampleDocsLink(href: string): string {
  const match =
    /^https:\/\/github\.com\/alibaba\/compileflow\/blob\/master\/docs\/(en|zh)\/((?:[A-Za-z0-9-]+\/)*[A-Za-z0-9-]+)\.md$/.exec(
      href
    )
  if (!match) return href
  const [, locale, path] = match
  const route = path.replace(/(^|\/)README$/, '$1')
  return (
    'https://compileflow.github.io/' +
    (locale === 'zh' ? 'zh/' : '') +
    'docs/' +
    (route && !route.endsWith('/') ? route + '/' : route)
  )
}

function DocsTab({ example }: { example: Example }) {
  const { t } = useTranslation()

  return example.documentation ? (
    <MarkdownRenderer
      content={example.documentation}
      resolveLink={isStandaloneMode() ? resolveExampleDocsLink : undefined}
    />
  ) : (
    <Empty description={t('detail.noDocs')} />
  )
}

function ExampleTabs({
  activeTabKey,
  example,
  execution,
  capabilityState,
  guide,
  onTabChange,
}: {
  activeTabKey: string
  example: Example
  execution: ExecutionState
  capabilityState: ReturnType<typeof useExecutionCapabilities>
  guide?: LocalJavaGuide
  onTabChange: (key: string) => void
}) {
  const { t } = useTranslation()
  const items = useMemo(
    () => [
      {
        key: 'overview',
        label: t('detail.tab.overview'),
        children: <OverviewTab example={example} />,
      },
      {
        key: 'code',
        label: t('detail.tab.code'),
        children: <CodeTab example={example} />,
      },
      ...(guide
        ? [
            {
              key: 'java',
              label: t('standalone.javaTab'),
              children: <LocalJavaTab guide={guide} />,
            },
          ]
        : []),
      {
        key: 'execute',
        label: t(isStandaloneMode() ? 'designer.debug.modeSimulation' : 'detail.tab.execute'),
        children: (
          <ExecuteTab
            example={example}
            execution={execution}
            capabilityState={capabilityState}
            hasParallelBranches={guide !== undefined && example.id === 'learn.tbbpm.parallel'}
          />
        ),
      },
      {
        key: 'docs',
        label: t('detail.tab.docs'),
        children: <DocsTab example={example} />,
      },
    ],
    [example, execution, capabilityState, guide, t]
  )

  return <Tabs activeKey={activeTabKey} onChange={onTabChange} items={items} />
}

function QuickActions({
  example,
  executing,
  executionDisabled,
  preferJava,
  onDownload,
  onExecute,
  onOpenInDesigner,
}: {
  example: Example
  executing: boolean
  executionDisabled: boolean
  preferJava?: boolean
  onDownload: () => void
  onExecute: () => void
  onOpenInDesigner: () => void
}) {
  const { t } = useTranslation()
  const hasSource = hasExampleSource(example)

  return (
    <section className={styles.exampleActions} aria-label={t('detail.quickActions')}>
      <Button
        type="primary"
        size="large"
        icon={<EditOutlined aria-hidden="true" />}
        onClick={onOpenInDesigner}
        disabled={!hasSource}
      >
        {t('detail.openInDesigner')}
      </Button>
      <Button
        size="large"
        icon={<PlayCircleOutlined aria-hidden="true" />}
        loading={executing}
        disabled={!hasSource || executionDisabled || executing}
        title={executing ? t('exec.previewPending') : undefined}
        onClick={onExecute}
      >
        {isStandaloneMode()
          ? t(preferJava ? 'standalone.javaGuide' : 'designer.debug.modeSimulation')
          : executing
            ? t('exec.executing')
            : t('exec.execute')}
      </Button>
      <Button
        size="large"
        icon={<DownloadOutlined aria-hidden="true" />}
        onClick={onDownload}
        disabled={!hasSource}
      >
        {t('common.download')}
      </Button>
      {!hasSource && <Text type="secondary">{t('detail.noCode')}</Text>}
    </section>
  )
}

function ExampleSidebar({
  allExamples,
  contentRef,
  example,
  examplesPath,
  learningProgress,
}: {
  allExamples: Example[]
  contentRef: RefObject<HTMLDivElement | null>
  example: Example
  examplesPath: string
  learningProgress: ReturnType<typeof useLearningProgress>
}) {
  return (
    <aside className={styles.sidebarColumn}>
      <div className={styles.sidebarStack}>
        <LearningProgressCard exampleId={example.id} learningProgress={learningProgress} />
        <TableOfContents contentRef={contentRef} />
        <RelatedExamples
          currentExample={example}
          allExamples={allExamples}
          examplesPath={examplesPath}
        />
      </div>
    </aside>
  )
}

function canOpenPreview(
  capabilities: ReturnType<typeof useExecutionCapabilities>['capabilities']
): boolean {
  return (
    isStandaloneMode() ||
    (capabilities?.previewEnabled === true &&
      (capabilities.target === 'PROCESS' || capabilities.admissionEnabled))
  )
}

function ExampleDetail() {
  const { message } = App.useApp()
  const { id } = useParams<{ id: string }>()
  const location = useLocation()
  const navigate = useNavigate()
  const { i18n, t } = useTranslation()
  const contentRef = useRef<HTMLDivElement>(null)
  const [activeTabKey, setActiveTabKey] = useState<string>('overview')
  const { allExamples, error, example: sourceExample, loading, retry } = useExampleData(id)
  const catalogIds = useMemo(() => allExamples?.map((item) => item.id) ?? null, [allExamples])
  const learningProgress = useLearningProgress(catalogIds)
  const language = i18n.resolvedLanguage || i18n.language
  const example = sourceExample ? localizeExample(sourceExample, t, language) : null
  const localizedExamples = useMemo(
    () => (allExamples ?? []).map((item) => localizeExample(item, t, language)),
    [allExamples, language, t]
  )
  const availableExamples =
    localizedExamples.length > 0 ? localizedExamples : example ? [example] : []
  usePageTitle('pageTitle.learn.detail', example?.name)
  const capabilityState = useExecutionCapabilities()
  const { capabilities } = capabilityState
  const processPreviewEnabled = capabilities?.target === 'PROCESS' && capabilities.previewEnabled
  const execution = useExampleExecution(example, processPreviewEnabled)
  const previewEnabled = canOpenPreview(capabilities)
  const examplesPath = getExamplesPath(location.state)

  useEffect(() => {
    setActiveTabKey('overview')
  }, [id])

  const handleBack = useCallback(() => {
    void navigate(examplesPath)
  }, [examplesPath, navigate])

  const handleOpenInDesigner = useCallback(() => {
    if (!example || !hasExampleSource(example)) return

    openDesignerFromExample(navigate, {
      modelType: example.modelType,
      exampleId: example.id,
    })
  }, [example, navigate])

  const handleDownload = useCallback(() => {
    if (!example || !hasExampleSource(example)) {
      message.warning(t('detail.noCode'))
      return
    }
    downloadExampleXml(example)
    message.success(t('detail.downloadSuccess', { name: example.name }))
  }, [example, t])

  if (loading) return <ExampleDetailSkeleton />
  if (error || !example) {
    return (
      <ExampleDetailError
        description={t(error ?? 'error.exampleNotFound')}
        onBack={handleBack}
        onRetry={error === 'error.networkError' ? retry : undefined}
      />
    )
  }

  const guide = isStandaloneMode() ? localJavaGuide(example) : undefined
  return (
    <div className={`fade-in ${styles.detailPage}`}>
      <Button icon={<ArrowLeftOutlined />} onClick={handleBack} className={styles.backButton}>
        {t('detail.back')}
      </Button>

      <ExampleHeader example={example} />
      <QuickActions
        example={example}
        executing={execution.executing}
        executionDisabled={!previewEnabled}
        preferJava={guide?.mappedScript}
        onDownload={handleDownload}
        onExecute={() => {
          setActiveTabKey(guide?.mappedScript ? 'java' : 'execute')
          if (processPreviewEnabled) void execution.onExecute()
        }}
        onOpenInDesigner={handleOpenInDesigner}
      />

      <div className={styles.contentLayout}>
        <div className={styles.mainColumn}>
          <div ref={contentRef} className={styles.tabPanel}>
            <ExampleTabs
              activeTabKey={activeTabKey}
              example={example}
              execution={execution}
              capabilityState={capabilityState}
              guide={guide}
              onTabChange={setActiveTabKey}
            />
          </div>
          <div className={styles.actionsSection}>
            <ExampleActions key={example.id} exampleId={example.id} exampleTitle={example.name} />
          </div>
        </div>

        <ExampleSidebar
          allExamples={availableExamples}
          contentRef={contentRef}
          example={example}
          examplesPath={examplesPath}
          learningProgress={learningProgress}
        />
      </div>

      <ExampleNavigation
        currentExample={example}
        allExamples={availableExamples}
        examplesPath={examplesPath}
      />
    </div>
  )
}

export default ExampleDetail
