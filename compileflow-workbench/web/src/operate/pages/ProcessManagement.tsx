import {
  CheckCircleOutlined,
  CopyOutlined,
  DeleteOutlined,
  DiffOutlined,
  EditOutlined,
  FileSearchOutlined,
  HistoryOutlined,
  MoreOutlined,
  PlusOutlined,
  RocketOutlined,
  SearchOutlined,
  UploadOutlined,
} from '@ant-design/icons'
import type { MenuProps, TableColumnsType } from 'antd'
import {
  Alert,
  App,
  Button,
  Dropdown,
  Input,
  Popconfirm,
  Select,
  Space,
  Spin,
  Table,
  Tooltip,
  Upload,
} from 'antd'
import type { TFunction } from 'i18next'
import { Suspense, useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useNavigate } from 'react-router-dom'

import { commandIntent, commitOutcome } from '@/operate/api/commandRecovery'
import {
  createProcess,
  deleteProcess,
  duplicateProcess,
  listProcesses,
  importProcessXml,
  publishProcess,
} from '@/shared/api/processes'
import { lazyRoute } from '@/shared/components/lazyRoute'
import { LoadErrorAlert } from '@/shared/components/LoadErrorAlert'
import { LocalizedModal } from '@/shared/components/LocalizedModal'
import type { ActiveFilter } from '@/shared/components/page'
import { DataPageShell, FilterBar, modelTypeToTagKind, SemanticTag } from '@/shared/components/page'
import { isOperateMockMode } from '@/shared/config/buildConfig'
import type { ProcessSummary, ProcessModelType } from '@/shared/contracts'
import { toError } from '@/shared/errors'
import { useDebounce } from '@/shared/hooks/useDebounce'
import { useExecutionCapabilities } from '@/shared/hooks/useExecutionCapabilities'
import { type FilterParsers, useFilterState } from '@/shared/hooks/useFilterState'
import { usePageTitle } from '@/shared/hooks/usePageTitle'
import { usePaginationItemRender } from '@/shared/hooks/usePaginationItemRender'
import { formatDateTime } from '@/shared/i18n/dateTime'
import { createUniqueId } from '@/shared/identifiers'
import { createLogger } from '@/shared/logging/logger'
import { openDesignerFromOperateProcessCode } from '@/shared/navigation/designerNavigation'
import { executionPath, type ExecutionTarget } from '@/shared/navigation/executionNavigation'
import { createOperateDeployWizardPath } from '@/shared/navigation/routes'
import { DEFAULT_BPMN_WITH_EVENTS_XML } from '@/shared/processes/bpmnTemplates'
import { withProcessXmlIdentity } from '@/shared/processes/processXmlIdentity'
import { DEFAULT_TBBPM_XML, TBBPM_STARTER_XML } from '@/shared/processes/tbbpmTemplates'

import {
  PublicationDiagnostics,
  publicationFailureFor,
  type PublicationFailure as PublicationDiagnostic,
} from './PublicationDiagnostics'
import { PublicationHistory, latestPublicationVersion } from './PublicationHistory'
import { usePublicationPreview } from './PublicationPreview'

const { Option } = Select
const { Search } = Input
const ChangeReview = lazyRoute(() => import('@/operate/comparison/ChangeReview'))
const logger = createLogger('ProcessManagement')
const PAGE_SIZE = 10
const MAX_PROCESS_CODE_LENGTH = 128
const MAX_PROCESS_NAME_CODE_POINTS = 256

type Navigate = ReturnType<typeof useNavigate>

interface ProcessFilterState {
  keyword: string
  type: ProcessModelType | ''
  page: number
}

const PROCESS_FILTER_DEFAULTS: ProcessFilterState = {
  keyword: '',
  type: '',
  page: 1,
}

const PROCESS_FILTER_PARSERS: FilterParsers<ProcessFilterState> = {
  type: (raw) => (raw === 'BPMN' || raw === 'TBBPM' ? raw : ''),
  page: (raw) => {
    const page = Number(raw)
    return Number.isInteger(page) && page > 0 ? page : 1
  },
}

interface PublicationFailure extends PublicationDiagnostic {
  pending?: { title: string; discard: () => void }
}

function publicationIntent(code: string, revision: string) {
  const intent = commandIntent(['publish', code, revision])
  return { idempotencyKey: intent.key, release: intent.release }
}

interface Review {
  code: string
  version?: string
}
type ReviewPublication = (review: Review) => void

interface ProcessManagementState {
  publicationFailure: PublicationFailure | null
  activeFilters: ActiveFilter[]
  clearFilters: () => void
  processType: ProcessModelType | ''
  processes: ProcessSummary[]
  handleCreateProcess: (type: ProcessModelType) => Promise<void>
  handleDelete: (code: string, revision: string) => Promise<void>
  handleDuplicate: (code: string, name: string) => Promise<void>
  handleImportXml: (file: File) => Promise<boolean>
  handlePublish: (code: string, revision: string) => Promise<void>
  publicationIntent: (code: string, revision: string) => { idempotencyKey: string }
  keywordInput: string
  loadError: boolean
  loading: boolean
  page: number
  removeFilter: (key: string) => void
  reload: () => void
  setProcessType: (value: ProcessModelType | '') => void
  setKeywordInput: (value: string) => void
  setPage: (page: number) => void
  total: number
}

function createActiveFilters(keyword: string, processType: ProcessModelType | ''): ActiveFilter[] {
  const filters: ActiveFilter[] = []
  if (keyword) filters.push({ key: 'keyword', label: keyword })
  if (processType) filters.push({ key: 'type', label: processType })
  return filters
}

function useProcessFilters() {
  const [filters, , clearAll, updateFilters] = useFilterState(
    PROCESS_FILTER_DEFAULTS,
    PROCESS_FILTER_PARSERS
  )
  const processType = filters.type
  const keywordInput = filters.keyword
  const keyword = useDebounce(keywordInput, 300)
  const page = filters.page

  const setKeywordInput = useCallback(
    (value: string) => updateFilters({ keyword: value, page: 1 }),
    [updateFilters]
  )
  const setProcessType = useCallback(
    (value: ProcessModelType | '') => updateFilters({ type: value, page: 1 }),
    [updateFilters]
  )
  const setPage = useCallback((value: number) => updateFilters({ page: value }), [updateFilters])

  const removeFilter = useCallback(
    (key: string) => {
      if (key === 'keyword') updateFilters({ keyword: '', page: 1 })
      if (key === 'type') updateFilters({ type: '', page: 1 })
    },
    [updateFilters]
  )
  const clearFilters = useCallback(() => clearAll(), [clearAll])
  const activeFilters = useMemo(
    () => createActiveFilters(keyword, processType),
    [keyword, processType]
  )

  return {
    activeFilters,
    clearFilters,
    processType,
    keyword,
    keywordInput,
    page,
    removeFilter,
    setKeywordInput,
    setPage,
    setProcessType,
  }
}

function useProcessListData(filters: ReturnType<typeof useProcessFilters>) {
  const [processes, setProcesses] = useState<ProcessSummary[]>([])
  const [loading, setLoading] = useState(false)
  const [loadError, setLoadError] = useState(false)
  const [total, setTotal] = useState(0)
  const loadGeneration = useRef(0)
  const activeReload = useRef<(() => Promise<void>) | null>(null)
  const currentFilters = useRef(filters)
  currentFilters.current = filters

  const loadProcesses = useCallback(async () => {
    const generation = ++loadGeneration.current
    setLoading(true)
    setLoadError(false)
    try {
      const response = await listProcesses({
        page: filters.page,
        pageSize: PAGE_SIZE,
        keyword: filters.keyword || undefined,
        type: filters.processType || undefined,
      })
      if (generation === loadGeneration.current) {
        if (
          response.data.length === 0 &&
          Number.isSafeInteger(response.total) &&
          response.total >= 0
        ) {
          const lastPage = Math.max(1, Math.ceil(response.total / PAGE_SIZE))
          const current = currentFilters.current
          if (
            filters.page > lastPage &&
            current.page === filters.page &&
            current.processType === filters.processType &&
            current.keywordInput === filters.keyword
          ) {
            current.setPage(lastPage)
            return
          }
        }
        setProcesses(response.data)
        setTotal(response.total)
      }
    } catch (error) {
      if (generation !== loadGeneration.current) return
      logger.error('Failed to load processes', toError(error))
      setLoadError(true)
    } finally {
      if (generation === loadGeneration.current) setLoading(false)
    }
  }, [filters.processType, filters.keyword, filters.page])

  useEffect(() => {
    activeReload.current = loadProcesses
    setProcesses([])
    setTotal(0)
    void loadProcesses()
    return () => {
      activeReload.current = null
      loadGeneration.current += 1
    }
  }, [loadProcesses])

  return { processes, loading, loadError, total, loadProcesses, activeReload }
}

function useProcessMutationLock(activeReload: { current: (() => Promise<void>) | null }) {
  const [mutating, setMutating] = useState(false)
  const activeMutation = useRef(false)
  const beginMutation = useCallback(() => {
    if (!activeReload.current || activeMutation.current) return false
    activeMutation.current = true
    setMutating(true)
    return true
  }, [activeReload])
  const endMutation = useCallback(() => {
    activeMutation.current = false
    if (activeReload.current) setMutating(false)
  }, [activeReload])
  return { beginMutation, endMutation, mutating }
}

function useProcessImport(
  beginMutation: () => boolean,
  endMutation: () => void,
  activeReload: { current: (() => Promise<void>) | null },
  message: ReturnType<typeof App.useApp>['message'],
  t: TFunction
) {
  return useCallback(
    async (file: File) => {
      if (!beginMutation()) return false
      try {
        await importProcessXml(file)
        if (!activeReload.current) return false
        message.success(t('process.importSuccess'))
        void activeReload.current()
      } catch (error) {
        if (!activeReload.current) return false
        logger.error('Failed to import process XML', toError(error), { fileName: file.name })
        message.error(t('process.importError'))
      } finally {
        endMutation()
      }
      return false
    },
    [activeReload, beginMutation, endMutation, message, t]
  )
}

function useProcessPublication(
  beginMutation: () => boolean,
  endMutation: () => void,
  activeReload: { current: (() => Promise<void>) | null },
  message: ReturnType<typeof App.useApp>['message'],
  t: TFunction,
  onReview?: ReviewPublication
) {
  const [publicationFailure, setPublicationFailure] = useState<PublicationFailure | null>(null)
  const handlePublish = useCallback(
    async (code: string, revision: string) => {
      if (!beginMutation()) return
      const intent = publicationIntent(code, revision)
      setPublicationFailure(null)
      try {
        const release = await publishProcess(code, revision, intent.idempotencyKey)
        intent.release()
        if (!activeReload.current) return
        message.success(t('process.publishSuccess'))
        if (isOperateMockMode()) onReview?.({ code, version: release.version })
        void activeReload.current()
      } catch (error) {
        if (!activeReload.current) return
        const failure = publicationFailureFor(error, code, revision, t)
        const outcome = commitOutcome(error)
        if (failure.projectionPending || outcome !== 'NOT_COMMITTED') {
          const title = failure.projectionPending
            ? 'process.projectionPending'
            : outcome === 'COMMITTED'
              ? 'process.publishCommitted'
              : 'process.publishUnknown'
          message.warning(t(title))
          setPublicationFailure({
            ...(failure.projectionPending
              ? failure
              : { processCode: code, messages: [t('process.publishRecovery')] }),
            pending: {
              title,
              discard: () => {
                intent.release()
                setPublicationFailure(null)
              },
            },
          })
          void activeReload.current()
          return
        }
        logger.error('Failed to publish process', toError(error), { code })
        setPublicationFailure(failure)
        message.error(t('process.publishError'))
      } finally {
        endMutation()
      }
    },
    [activeReload, beginMutation, endMutation, message, t, onReview]
  )

  return { handlePublish, publicationFailure }
}

export function useProcessManagementData(
  t: TFunction,
  navigate: Navigate,
  onReview?: ReviewPublication
): ProcessManagementState {
  const { message } = App.useApp()
  const filters = useProcessFilters()
  const { processes, loading, loadError, total, loadProcesses, activeReload } =
    useProcessListData(filters)
  const { beginMutation, endMutation, mutating } = useProcessMutationLock(activeReload)
  const { handlePublish, publicationFailure } = useProcessPublication(
    beginMutation,
    endMutation,
    activeReload,
    message,
    t,
    onReview
  )
  const handleImportXml = useProcessImport(beginMutation, endMutation, activeReload, message, t)
  const handleDelete = useCallback(
    async (code: string, revision: string) => {
      if (!beginMutation()) return
      try {
        await deleteProcess(code, revision)
        if (!activeReload.current) return
        message.success(t('process.deleteSuccess'))
        void activeReload.current()
      } catch (error) {
        if (!activeReload.current) return
        logger.error('Failed to delete process', toError(error), { code })
        message.error(t('process.deleteError'))
      } finally {
        endMutation()
      }
    },
    [beginMutation, endMutation, message, t]
  )
  const handleDuplicate = useCallback(
    async (code: string, name: string) => {
      if (!beginMutation()) return
      try {
        const codeSuffix = `_copy_${createUniqueId()}`
        const nameSuffix = t('process.duplicateSuffix')
        const namePrefix = [...name]
          .slice(0, MAX_PROCESS_NAME_CODE_POINTS - [...nameSuffix].length)
          .join('')
        await duplicateProcess(
          code,
          `${code.slice(0, MAX_PROCESS_CODE_LENGTH - codeSuffix.length)}${codeSuffix}`,
          `${namePrefix}${nameSuffix}`
        )
        if (!activeReload.current) return
        message.success(t('process.duplicateSuccess'))
        void activeReload.current()
      } catch (error) {
        if (!activeReload.current) return
        logger.error('Failed to duplicate process', toError(error), { code })
        message.error(t('process.duplicateError'))
      } finally {
        endMutation()
      }
    },
    [beginMutation, endMutation, message, t]
  )
  const handleCreateProcess = useCallback(
    async (type: ProcessModelType) => {
      if (!beginMutation()) return
      const code = `process-${createUniqueId()}`
      try {
        const name = t('process.newProcessDefaultName')
        await createProcess({
          code,
          name,
          type,
          xml: withProcessXmlIdentity(
            type === 'TBBPM'
              ? isOperateMockMode()
                ? TBBPM_STARTER_XML
                : DEFAULT_TBBPM_XML
              : DEFAULT_BPMN_WITH_EVENTS_XML,
            type,
            code,
            name
          ),
          description: '',
        })
        if (!activeReload.current) return
        openDesignerFromOperateProcessCode(navigate, {
          processCode: code,
          modelType: type.toLowerCase(),
        })
      } catch (error) {
        if (!activeReload.current) return
        logger.error('Failed to create process', toError(error), { code, type })
        message.error(t('process.createError'))
      } finally {
        endMutation()
      }
    },
    [beginMutation, endMutation, navigate, t]
  )

  return {
    activeFilters: filters.activeFilters,
    clearFilters: filters.clearFilters,
    processType: filters.processType,
    processes,
    handleCreateProcess,
    handleDelete,
    handleDuplicate,
    handleImportXml,
    handlePublish,
    publicationIntent,
    publicationFailure,
    keywordInput: filters.keywordInput,
    loadError,
    loading: loading || mutating,
    page: filters.page,
    removeFilter: filters.removeFilter,
    reload: () => void loadProcesses(),
    setProcessType: filters.setProcessType,
    setKeywordInput: filters.setKeywordInput,
    setPage: filters.setPage,
    total,
  }
}

function ReviewChangesAction() {
  const { t } = useTranslation()
  const [open, setOpen] = useState(false)
  return (
    <>
      <Button icon={<DiffOutlined />} onClick={() => setOpen(true)}>
        {t('comparison.title')}
      </Button>
      {open && (
        <LocalizedModal
          open
          centered
          width={960}
          title={t('comparison.title')}
          footer={null}
          onCancel={() => setOpen(false)}
        >
          <Suspense fallback={<Spin />}>
            <ChangeReview />
          </Suspense>
        </LocalizedModal>
      )}
    </>
  )
}

function ProcessPageActions({
  onCreate,
  onImport,
  t,
}: {
  onCreate: (type: ProcessModelType) => Promise<void>
  onImport: (file: File) => Promise<boolean>
  t: TFunction
}) {
  const createMenuItems: MenuProps['items'] = [
    {
      key: 'TBBPM',
      label: t('workspace.newTbbpmAction'),
      onClick: () => {
        void onCreate('TBBPM')
      },
    },
    {
      key: 'BPMN',
      label: t('workspace.newBpmnAction'),
      onClick: () => {
        void onCreate('BPMN')
      },
    },
  ]

  return (
    <Space wrap>
      <ReviewChangesAction />
      <Upload
        accept=".xml,.bpmn,.bpm"
        showUploadList={false}
        beforeUpload={(file) => {
          void onImport(file)
          return false
        }}
      >
        <Button icon={<UploadOutlined />}>{t('process.import')}</Button>
      </Upload>
      <Dropdown menu={{ items: createMenuItems }} trigger={['click']}>
        <Button type="primary" icon={<PlusOutlined />}>
          {t('process.create')}
        </Button>
      </Dropdown>
    </Space>
  )
}

function ProcessFilters({ state, t }: { state: ProcessManagementState; t: TFunction }) {
  return (
    <FilterBar
      activeFilters={state.activeFilters}
      onRemoveFilter={state.removeFilter}
      onClearAll={state.clearFilters}
      activeLabel={t('filters.active')}
      clearLabel={t('filters.clear')}
    >
      <Search
        placeholder={t('process.searchPlaceholder')}
        aria-label={t('process.searchPlaceholder')}
        value={state.keywordInput}
        enterButton={<SearchOutlined aria-label={t('common.search')} />}
        onSearch={state.setKeywordInput}
        onChange={(event) => state.setKeywordInput(event.target.value)}
        style={{ width: 200 }}
        prefix={<SearchOutlined aria-hidden="true" />}
        allowClear
      />
      <Select<ProcessModelType>
        placeholder={t('process.allTypes')}
        aria-label={t('process.allTypes')}
        style={{ width: 120 }}
        allowClear
        value={state.processType || undefined}
        onChange={(value) => state.setProcessType(value ?? '')}
      >
        <Option value="BPMN">BPMN</Option>
        <Option value="TBBPM">TBBPM</Option>
      </Select>
    </FilterBar>
  )
}

function ProcessRowActions({
  process,
  target,
  navigate,
  onDelete,
  onDuplicate,
  onCheck,
  onPublish,
  onReview,
  t,
}: {
  process: ProcessSummary
  target: ExecutionTarget | undefined
  navigate: Navigate
  onDelete: (code: string, revision: string) => Promise<void>
  onDuplicate: (code: string, name: string) => Promise<void>
  onCheck: (process: ProcessSummary) => void
  onPublish: (code: string, revision: string) => Promise<void>
  onReview: ReviewPublication
  t: TFunction
}) {
  const { modal } = App.useApp()
  const deleteConfirmation = useRef<ReturnType<typeof modal.confirm> | null>(null)
  useEffect(() => () => deleteConfirmation.current?.destroy(), [])
  const openPublished = (path: string) => {
    if (isOperateMockMode() && !latestPublicationVersion(process.code))
      onReview({ code: process.code })
    else void navigate(path)
  }
  const path = executionPath(target, { processCode: process.code })
  const moreItems: MenuProps['items'] = [
    ...(path
      ? [
          {
            key: 'execute',
            label: t(isOperateMockMode() ? 'executions.submit' : 'studio.execution'),
            onClick: () => openPublished(path),
          },
        ]
      : []),
    ...(!isOperateMockMode()
      ? [
          {
            key: 'publication-preview',
            icon: <FileSearchOutlined />,
            label: t('publicationCheck.title'),
            onClick: () => onCheck(process),
          },
        ]
      : []),
    {
      key: 'publish',
      icon: <CheckCircleOutlined />,
      label: t('process.publish'),
      onClick: () => {
        void onPublish(process.code, process.revision)
      },
    },
    {
      key: 'duplicate',
      icon: <CopyOutlined />,
      label: t('common.duplicate'),
      onClick: () => {
        void onDuplicate(process.code, process.name)
      },
    },
    {
      key: 'delete',
      icon: <DeleteOutlined />,
      label: t('common.delete'),
      danger: true,
      onClick: () => {
        deleteConfirmation.current?.destroy()
        deleteConfirmation.current = modal.confirm({
          title: t('process.deleteConfirm'),
          okText: t('common.yes'),
          cancelText: t('common.no'),
          okButtonProps: { danger: true },
          onOk: () => onDelete(process.code, process.revision),
        })
      },
    },
  ]

  return (
    <Space size="small">
      <Tooltip title={t('process.editInDesigner')}>
        <Button
          type="link"
          size="small"
          icon={<EditOutlined />}
          onClick={() =>
            openDesignerFromOperateProcessCode(navigate, {
              processCode: process.code,
              modelType: process.type,
            })
          }
        >
          {t('common.edit')}
        </Button>
      </Tooltip>
      <Button
        type="link"
        size="small"
        icon={<RocketOutlined />}
        onClick={() => openPublished(createOperateDeployWizardPath({ processCode: process.code }))}
      >
        {t('deployment.deploy')}
      </Button>
      <Dropdown menu={{ items: moreItems }} trigger={['click']}>
        <Button
          type="link"
          size="small"
          icon={<MoreOutlined />}
          aria-label={`${t('common.more')}: ${process.name}`}
        />
      </Dropdown>
    </Space>
  )
}

function createProcessColumns({
  target,
  navigate,
  onDelete,
  onDuplicate,
  onCheck,
  onPublish,
  onReview,
  t,
}: {
  target: ExecutionTarget | undefined
  navigate: Navigate
  onDelete: (code: string, revision: string) => Promise<void>
  onDuplicate: (code: string, name: string) => Promise<void>
  onCheck: (process: ProcessSummary) => void
  onPublish: (code: string, revision: string) => Promise<void>
  onReview: ReviewPublication
  t: TFunction
}): TableColumnsType<ProcessSummary> {
  return [
    { title: t('process.code'), dataIndex: 'code', key: 'code', width: 150 },
    {
      title: t('process.name'),
      dataIndex: 'name',
      key: 'name',
      width: 200,
      responsive: ['sm'],
    },
    {
      title: t('process.type'),
      dataIndex: 'type',
      key: 'type',
      width: 100,
      responsive: ['md'],
      render: (type: string) => <SemanticTag kind={modelTypeToTagKind(type)}>{type}</SemanticTag>,
    },
    ...(isOperateMockMode()
      ? [
          {
            title: t('process.history'),
            key: 'history',
            width: 156,
            render: (_: unknown, process: ProcessSummary) => (
              <Button
                type="link"
                size="small"
                icon={<HistoryOutlined />}
                aria-label={t('process.history') + ' · ' + process.code}
                onClick={() => onReview({ code: process.code })}
              >
                {latestPublicationVersion(process.code) ?? t('process.unpublished')}
              </Button>
            ),
          },
        ]
      : []),
    {
      title: t('process.createdBy'),
      dataIndex: 'createdBy',
      key: 'createdBy',
      width: 120,
      responsive: ['lg'],
    },
    {
      title: t('process.updatedAt'),
      dataIndex: 'updatedAt',
      key: 'updatedAt',
      width: 180,
      responsive: ['lg'],
      render: formatDateTime,
    },
    {
      title: t('common.actions'),
      key: 'actions',
      width: 160,
      fixed: 'right',
      render: (_: unknown, process: ProcessSummary) => (
        <ProcessRowActions
          process={process}
          target={target}
          navigate={navigate}
          onDelete={onDelete}
          onDuplicate={onDuplicate}
          onCheck={onCheck}
          onPublish={onPublish}
          onReview={onReview}
          t={t}
        />
      ),
    },
  ]
}

function ProcessManagement() {
  usePageTitle('pageTitle.operate.processes')
  const navigate = useNavigate()
  const { t } = useTranslation()
  const paginationItemRender = usePaginationItemRender()
  const [review, setReview] = useState<Review>()
  const state = useProcessManagementData(t, navigate, setReview)
  const reviewed = review && state.processes.find((process) => process.code === review.code)
  const { check, dialog } = usePublicationPreview(
    state.processes,
    state.publicationIntent,
    state.reload
  )
  const { capabilities } = useExecutionCapabilities()
  const target = capabilities?.target
  const columns = useMemo(
    () =>
      createProcessColumns({
        target,
        navigate,
        onDelete: state.handleDelete,
        onDuplicate: state.handleDuplicate,
        onCheck: check,
        onPublish: state.handlePublish,
        onReview: setReview,
        t,
      }),
    [target, navigate, state.handleDelete, state.handleDuplicate, check, state.handlePublish, t]
  )

  return (
    <DataPageShell
      title={t('process.management')}
      accent="operate"
      eyebrow={t('nav.operate')}
      subtitle={t(isOperateMockMode() ? 'process.demoManagementDesc' : 'process.managementDesc')}
      actions={
        <ProcessPageActions
          onCreate={state.handleCreateProcess}
          onImport={state.handleImportXml}
          t={t}
        />
      }
      filters={<ProcessFilters state={state} t={t} />}
    >
      {reviewed && (
        <PublicationHistory
          key={review?.version ?? reviewed.code}
          process={reviewed}
          onClose={() => setReview(undefined)}
          loading={state.loading}
          onPublish={state.handlePublish}
        />
      )}
      {state.loadError && <LoadErrorAlert onRetry={state.reload} />}
      {dialog}
      {state.publicationFailure && (
        <Alert
          type={state.publicationFailure.pending ? 'warning' : 'error'}
          showIcon
          title={`${t(state.publicationFailure.pending?.title ?? 'process.publishError')} (${state.publicationFailure.processCode})`}
          action={
            state.publicationFailure.pending && (
              <Popconfirm
                title={t('process.discardPendingWarning')}
                onConfirm={state.publicationFailure.pending.discard}
              >
                <Button disabled={state.loading}>{t('process.discardPending')}</Button>
              </Popconfirm>
            )
          }
          description={
            <PublicationDiagnostics
              failure={state.publicationFailure}
              modelType={
                state.processes.find(
                  (process) => process.code === state.publicationFailure?.processCode
                )?.type
              }
            />
          }
        />
      )}
      <Table
        dataSource={state.processes}
        columns={columns}
        rowKey="code"
        loading={state.loading}
        pagination={{
          current: state.page,
          pageSize: PAGE_SIZE,
          total: state.total,
          itemRender: paginationItemRender,
          onChange: state.setPage,
          showSizeChanger: false,
          showTotal: (totalCount) => t('common.totalItems', { total: totalCount }),
        }}
        scroll={{ x: 'max-content' }}
      />
    </DataPageShell>
  )
}

export default ProcessManagement
