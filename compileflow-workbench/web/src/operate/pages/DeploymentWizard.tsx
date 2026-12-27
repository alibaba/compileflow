import { CheckOutlined, LoadingOutlined, RocketOutlined } from '@ant-design/icons'
import {
  Alert,
  App,
  AutoComplete,
  Button,
  Form,
  Input,
  InputNumber,
  Result,
  Select,
  Space,
  Steps,
} from 'antd'
import { isAxiosError } from 'axios'
import type { TFunction } from 'i18next'
import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useNavigate, useSearchParams } from 'react-router-dom'

import { commandIntent, commitOutcome, type CommitOutcome } from '@/operate/api/commandRecovery'
import { createDeployment, getDeploymentRoute } from '@/operate/api/deployments'
import { PublishedVersionReviewButton } from '@/operate/components/PublishedVersionReview'
import { parseProblemDetail } from '@/shared/api/errorHandler'
import { getMockDeploymentRoute } from '@/shared/api/mockProcessData'
import { listPublishedProcesses, listProcessVersions } from '@/shared/api/processes'
import { LoadErrorAlert } from '@/shared/components/LoadErrorAlert'
import { PageHeader } from '@/shared/components/page'
import { isOperateMockMode } from '@/shared/config/buildConfig'
import { DEPLOYMENT_ALIAS_PRESETS, getDeploymentAliasPreset } from '@/shared/constants'
import type {
  DeploymentRequest,
  DeploymentRoute,
  DeploymentStrategy,
  ProcessVersion,
} from '@/shared/contracts'
import { useDebounce } from '@/shared/hooks/useDebounce'
import { usePageTitle } from '@/shared/hooks/usePageTitle'
import { buildDeploymentDetailPath, ROUTES } from '@/shared/navigation/routes'

import styles from './DeploymentWizard.module.css'

const { Option } = Select
const { TextArea } = Input

type DeployStatus = 'idle' | 'deploying' | 'success'

interface DeploymentFormValues {
  processCode?: string
  version?: string
  alias?: string
  strategy?: DeploymentStrategy
  canaryWeightBps?: number
  notes?: string
}

type DeploymentForm = ReturnType<typeof Form.useForm<DeploymentFormValues>>[0]
type Navigate = ReturnType<typeof useNavigate>

interface WizardStep {
  content: string
  title: string
}

interface RouteReview {
  fingerprint: string
  state: 'conflict' | 'loading' | 'failed' | 'ready'
  route?: DeploymentRoute
  refreshed?: boolean
  outcome?: CommitOutcome
  warning?: string
}

interface DeploymentWizardState {
  canAdvance: boolean
  routeWarning?: string
  stableVersion?: string
  createdDeploymentId: string | undefined
  current: number
  deployStatus: DeployStatus
  hasMoreProcesses: boolean
  hasMoreVersions: boolean
  loadMoreProcesses: () => void
  loadMoreVersions: () => void
  processOptions: string[]
  processesError: boolean
  processesLoading: boolean
  processVersions: ProcessVersion[]
  form: DeploymentForm
  formData: DeploymentFormValues
  handleDeploy: () => Promise<void>
  handleProcessSearch: (keyword: string) => void
  handleNext: () => Promise<void>
  handlePrev: () => void
  handleReset: () => void
  handleVersionSearch: (prefix: string) => void
  handleVersionSelection: (version: string) => void
  retryProcesses: () => void
  retryVersions: () => void
  reloadRoute: () => Promise<void>
  routeReview: RouteReview | undefined
  selectedAliasPreset: ReturnType<typeof getDeploymentAliasPreset> | undefined
  selectedVersion: ProcessVersion | undefined
  selectedStrategy: DeploymentFormValues['strategy']
  versionsLoading: boolean
  versionsError: boolean
}

function createSteps(t: TFunction): WizardStep[] {
  return [
    { title: t('deployment.wizard.selectProcess'), content: t('deployment.wizard.step1.desc') },
    {
      title: t('deployment.wizard.selectAlias'),
      content: t('deployment.wizard.step2.desc'),
    },
    { title: t('deployment.wizard.confirm'), content: t('deployment.wizard.step3.desc') },
  ]
}

function deploymentFields(
  formData: DeploymentFormValues
): Omit<DeploymentRequest, 'expectedRouteRevision' | 'idempotencyKey'> {
  const processCode = formData.processCode
  if (!processCode || !formData.version || !formData.alias) {
    throw new Error('Deployment form is incomplete')
  }
  return {
    processCode,
    version: formData.version,
    alias: formData.alias,
    strategy: formData.strategy ?? 'all_at_once',
    canaryWeightBps: formData.strategy === 'canary' ? formData.canaryWeightBps : undefined,
    notes: formData.notes,
  }
}

function useInitialProcessSelection(
  form: DeploymentForm,
  initialProcessCode: string | undefined
): void {
  useEffect(() => {
    if (initialProcessCode) {
      form.setFieldsValue({ processCode: initialProcessCode })
    }
  }, [form, initialProcessCode])
}

function deploymentWarning(
  route: DeploymentRoute | undefined,
  strategy: DeploymentFormValues['strategy'],
  version?: string
) {
  if (route?.candidateVersion) return 'deployment.activeCanary'
  if (strategy !== 'canary') return
  if (!route?.stableVersion) return 'deployment.needStable'
  if (route.stableVersion === version) return 'deployment.sameCanary'
}

function useCanAdvance(
  form: DeploymentForm,
  current: number,
  selectedProcessCode: string | undefined,
  selectedStrategy: DeploymentFormValues['strategy'],
  alias: string | undefined
): boolean {
  const version = Form.useWatch('version', form)
  const canaryWeight = Form.useWatch('canaryWeightBps', form)

  if (current === 0) return Boolean(selectedProcessCode && version)
  if (current !== 1) return true
  if (!alias) return false
  return (
    selectedStrategy !== 'canary' ||
    Boolean(canaryWeight && canaryWeight >= 1 && canaryWeight <= 9_999)
  )
}

async function validatedStepValues(
  form: DeploymentForm
): Promise<DeploymentFormValues | undefined> {
  try {
    return await form.validateFields()
  } catch {
    // Ant Design displays field errors inline.
    return undefined
  }
}

function useProcessOptions(
  initialProcessCode: string | undefined,
  selectedProcessCode: string | undefined,
  onMissingSelection: (code: string) => void
) {
  const [processOptions, setProcessOptions] = useState<string[]>([])
  const [processesError, setProcessesError] = useState(false)
  const [processesLoading, setProcessesLoading] = useState(false)
  const [processSearch, setProcessSearch] = useState('')
  const [processCursor, setProcessCursor] = useState<string | null>(null)
  const failedCursor = useRef<string | undefined>(undefined)
  const processKeyword = useDebounce(processSearch, 300)
  const requestGeneration = useRef(0)

  const loadProcesses = useCallback(
    async (cursor?: string) => {
      const generation = ++requestGeneration.current
      try {
        setProcessesLoading(true)
        setProcessesError(false)
        const response = await listPublishedProcesses({
          limit: 100,
          codePrefix: processKeyword || undefined,
          cursor,
        })
        if (generation !== requestGeneration.current) return
        const pinnedCode = selectedProcessCode ?? initialProcessCode
        let codes = [...response.codes]
        if (!cursor && pinnedCode && !codes.includes(pinnedCode)) {
          const selected = await listPublishedProcesses({ codePrefix: pinnedCode, limit: 1 })
          if (generation !== requestGeneration.current) return
          if (selected.codes.includes(pinnedCode)) codes = [pinnedCode, ...codes]
          else onMissingSelection(pinnedCode)
        }
        setProcessOptions((previous) =>
          Array.from(new Set([...(cursor ? previous : []), ...codes]))
        )
        setProcessCursor(response.nextCursor)
        failedCursor.current = undefined
      } catch {
        if (generation === requestGeneration.current) {
          failedCursor.current = cursor
          setProcessesError(true)
        }
      } finally {
        if (generation === requestGeneration.current) setProcessesLoading(false)
      }
    },
    [initialProcessCode, onMissingSelection, processKeyword, selectedProcessCode]
  )

  useEffect(() => {
    setProcessCursor(null)
    setProcessOptions([])
    void loadProcesses()
    return () => {
      requestGeneration.current += 1
    }
  }, [loadProcesses])

  return {
    processOptions,
    processesError,
    processesLoading: processesLoading || processKeyword !== processSearch,
    hasMoreProcesses: Boolean(processCursor),
    loadMoreProcesses: () => {
      if (processCursor && !processesLoading && processKeyword === processSearch)
        void loadProcesses(processCursor)
    },
    handleProcessSearch: setProcessSearch,
    resetProcessSearch: () => setProcessSearch(''),
    retryProcesses: () => void loadProcesses(failedCursor.current),
  }
}

interface VersionQueryCursor {
  processCode: string
  prefix: string
  cursor: string | undefined
}

function useProcessVersions(
  form: DeploymentForm,
  selectedProcessCode: string | undefined,
  initialProcessCode?: string,
  initialVersion?: string
) {
  const pendingSelection = useRef(initialVersion)
  const [processVersions, setProcessVersions] = useState<ProcessVersion[]>([])
  const [selectedVersion, setSelectedVersion] = useState<ProcessVersion>()
  const [versionsLoading, setVersionsLoading] = useState(false)
  const [versionsError, setVersionsError] = useState(false)
  const [versionSearch, setVersionSearch] = useState('')
  const [versionCursor, setVersionCursor] = useState<VersionQueryCursor>()
  const failedCursor = useRef<VersionQueryCursor | undefined>(undefined)
  const requestGeneration = useRef(0)
  const versionPrefix = useDebounce(versionSearch, 300)

  useEffect(() => {
    form.setFields([{ name: 'version', value: undefined, errors: [] }])
    setVersionSearch('')
    setSelectedVersion(undefined)
    setProcessVersions([])
    setVersionCursor(undefined)
  }, [form, selectedProcessCode])

  const loadVersions = useCallback(
    async (cursor?: string) => {
      const generation = ++requestGeneration.current
      if (!selectedProcessCode) {
        setProcessVersions([])
        setVersionCursor(undefined)
        setVersionsLoading(false)
        return
      }
      setVersionsLoading(true)
      setVersionsError(false)
      try {
        const response = await listProcessVersions(selectedProcessCode, {
          limit: 100,
          versionPrefix: versionPrefix || undefined,
          cursor,
        })
        if (generation !== requestGeneration.current) return
        const requested = pendingSelection.current
        pendingSelection.current = undefined
        if (requested && selectedProcessCode === initialProcessCode && !versionPrefix && !cursor) {
          const selected = response.data.find(
            (item) => item.processCode === selectedProcessCode && item.version === requested
          )
          if (selected) {
            form.setFieldValue('version', requested)
            setSelectedVersion(selected)
          }
        }
        setProcessVersions((previous) =>
          Array.from(
            new Map(
              [...(cursor ? previous : []), ...response.data].map((version) => [
                version.version,
                version,
              ])
            ).values()
          )
        )
        setVersionCursor({
          processCode: selectedProcessCode,
          prefix: versionPrefix,
          cursor: response.nextCursor ?? undefined,
        })
        failedCursor.current = undefined
      } catch {
        if (generation === requestGeneration.current) {
          failedCursor.current = { processCode: selectedProcessCode, prefix: versionPrefix, cursor }
          setVersionsError(true)
        }
      } finally {
        if (generation === requestGeneration.current) setVersionsLoading(false)
      }
    },
    [form, initialProcessCode, selectedProcessCode, versionPrefix]
  )

  useEffect(() => {
    // Keep visible choices selectable until the same process's next search succeeds.
    setVersionCursor(undefined)
    failedCursor.current = undefined
    void loadVersions()
    return () => {
      requestGeneration.current += 1
    }
  }, [loadVersions])

  const currentCursor =
    versionCursor?.processCode === selectedProcessCode &&
    versionCursor?.prefix === versionSearch &&
    versionPrefix === versionSearch
      ? versionCursor?.cursor
      : undefined

  return {
    processVersions: processVersions.filter(
      (version) => version.processCode === selectedProcessCode
    ),
    handleVersionSearch: setVersionSearch,
    handleVersionSelection: (value: string) => {
      setSelectedVersion(
        processVersions.find(
          (version) => version.processCode === selectedProcessCode && version.version === value
        )
      )
    },
    selectedVersion:
      selectedVersion?.processCode === selectedProcessCode ? selectedVersion : undefined,
    hasMoreVersions: Boolean(currentCursor),
    loadMoreVersions: () => {
      if (currentCursor && !versionsLoading) void loadVersions(currentCursor)
    },
    retryVersions: () => {
      if (versionPrefix !== versionSearch) return
      const failure = failedCursor.current
      const cursor =
        failure?.processCode === selectedProcessCode && failure?.prefix === versionPrefix
          ? failure?.cursor
          : undefined
      void loadVersions(cursor)
    },
    versionsError,
    versionsLoading: versionsLoading || versionPrefix !== versionSearch,
  }
}

function isRouteRevisionConflict(error: unknown): boolean {
  return (
    isAxiosError(error) &&
    error.response?.status === 409 &&
    parseProblemDetail(error.response.data)?.code === 'CONCURRENT_MODIFICATION'
  )
}

function deploymentFailureNotice(outcome: CommitOutcome, conflict: boolean) {
  if (conflict) return 'deployment.wizard.routeConflict'
  if (outcome === 'NOT_COMMITTED') return 'deployment.wizard.notCommitted'
  if (outcome === 'UNKNOWN') return 'deployment.wizard.deployFailed'
}

function useDeploymentSubmission(formData: DeploymentFormValues, t: TFunction) {
  const { message } = App.useApp()
  const [deployStatus, setDeployStatus] = useState<DeployStatus>('idle')
  const [createdDeploymentId, setCreatedDeploymentId] = useState<string>()
  const [routeReview, setRouteReview] = useState<RouteReview>()
  const submitting = useRef(false)
  const active = useRef(true)
  const fingerprint =
    formData.processCode && formData.version && formData.alias
      ? JSON.stringify(deploymentFields(formData))
      : undefined
  const review = routeReview?.fingerprint === fingerprint ? routeReview : undefined

  useEffect(() => {
    active.current = true
    return () => {
      active.current = false
    }
  }, [])

  const readRoute = useCallback(
    async (values: DeploymentFormValues, refresh = false) => {
      if (submitting.current) return
      const fields = deploymentFields(values)
      const fingerprint = JSON.stringify(fields)
      // Back -> Review must never silently rebase a previously submitted command.
      if (!refresh && routeReview?.fingerprint === fingerprint) return
      submitting.current = true
      setDeployStatus('idle')
      setRouteReview({ fingerprint, state: 'loading', refreshed: refresh })
      try {
        const route = await getDeploymentRoute(fields.processCode, fields.alias)
        const warning =
          deploymentWarning(route, fields.strategy, fields.version) ??
          (route?.stableVersion === fields.version ? 'deployment.wizard.alreadyStable' : undefined)
        setRouteReview({ fingerprint, state: 'ready', route, warning, refreshed: refresh })
      } catch {
        setRouteReview({ fingerprint, state: 'failed', refreshed: refresh })
      } finally {
        submitting.current = false
      }
    },
    [routeReview]
  )

  const handleDeploy = useCallback(async () => {
    if (submitting.current || review?.state !== 'ready' || review.warning) return
    submitting.current = true
    setDeployStatus('deploying')
    const expectedRouteRevision = review.route?.revision ?? '0'
    const intent = commandIntent(['deploy', review.fingerprint, expectedRouteRevision])
    try {
      const deployment = await createDeployment({
        ...deploymentFields(formData),
        expectedRouteRevision,
        idempotencyKey: intent.key,
      })
      intent.release()
      setCreatedDeploymentId(deployment.id)
      setDeployStatus('success')
    } catch (error) {
      const outcome = review.outcome === 'COMMITTED' ? 'COMMITTED' : commitOutcome(error)
      const conflict = outcome === 'NOT_COMMITTED' && isRouteRevisionConflict(error)
      if (conflict) intent.release()
      setDeployStatus('idle')
      if (conflict) {
        setRouteReview({ fingerprint: review.fingerprint, state: 'conflict' })
      } else {
        setRouteReview({ ...review, outcome })
      }
      const notice = deploymentFailureNotice(outcome, conflict)
      if (active.current && notice) message.error(t(notice))
    } finally {
      submitting.current = false
    }
  }, [formData, message, review, t])

  const resetDeployment = useCallback(() => {
    setCreatedDeploymentId(undefined)
    setDeployStatus('idle')
    setRouteReview(undefined)
  }, [])

  return {
    createdDeploymentId,
    deployStatus,
    handleDeploy,
    readRoute,
    reloadRoute: () => readRoute(formData, true),
    resetDeployment,
    routeReview: review,
  }
}

function previewMockRoute(
  current: number,
  alias: string | undefined,
  code: string | undefined,
  strategy: DeploymentFormValues['strategy'],
  version?: string
) {
  if (current !== 1 || !alias || !code || !isOperateMockMode()) return {}
  const route = getMockDeploymentRoute(code, alias)
  return { route, routeWarning: deploymentWarning(route, strategy, version) }
}

function useDeploymentWizardState(
  initialProcessCode: string | undefined,
  initialVersion: string | undefined,
  onMissingInitialProcess: (code: string) => void,
  t: TFunction
): DeploymentWizardState {
  const [current, setCurrent] = useState(0)
  const [formData, setFormData] = useState<DeploymentFormValues>(
    initialProcessCode ? { processCode: initialProcessCode } : {}
  )
  const [form] = Form.useForm<DeploymentFormValues>()
  const selectedStrategy = Form.useWatch('strategy', form) ?? formData.strategy ?? 'all_at_once'
  const selectedProcessCode = Form.useWatch('processCode', form) ?? formData.processCode
  const alias = Form.useWatch('alias', form)
  const { route, routeWarning } = previewMockRoute(
    current,
    alias,
    selectedProcessCode,
    selectedStrategy,
    formData.version
  )
  const canAdvance =
    useCanAdvance(form, current, selectedProcessCode, selectedStrategy, alias) && !routeWarning
  const clearMissingSelection = useCallback(
    (code: string) => {
      if (form.getFieldValue('processCode') === code) {
        form.setFieldValue('processCode', undefined)
        setFormData((previous) => ({ ...previous, processCode: undefined, version: undefined }))
      }
      onMissingInitialProcess(code)
    },
    [form, onMissingInitialProcess]
  )
  const processOptions = useProcessOptions(
    initialProcessCode,
    selectedProcessCode,
    clearMissingSelection
  )
  const processVersions = useProcessVersions(
    form,
    selectedProcessCode,
    initialProcessCode,
    initialVersion
  )

  useInitialProcessSelection(form, initialProcessCode)

  const selectedVersion =
    processVersions.selectedVersion?.processCode === formData.processCode &&
    processVersions.selectedVersion?.version === formData.version
      ? processVersions.selectedVersion
      : undefined
  const selectedAliasPreset = formData.alias ? getDeploymentAliasPreset(formData.alias) : undefined
  const deployment = useDeploymentSubmission(formData, t)
  const advancing = useRef(false)
  const handleNext = useCallback(async () => {
    if (advancing.current) return
    advancing.current = true
    try {
      const values = await validatedStepValues(form)
      if (!values) return
      const reviewedValues = { ...formData, ...values }
      setFormData(reviewedValues)
      setCurrent((step) => step + 1)
      if (current === 1) await deployment.readRoute(reviewedValues)
    } finally {
      advancing.current = false
    }
  }, [current, deployment.readRoute, form, formData])

  const handlePrev = useCallback(() => setCurrent((step) => step - 1), [])

  const handleReset = useCallback(() => {
    setCurrent(0)
    setFormData({})
    processOptions.resetProcessSearch()
    form.resetFields()
    deployment.resetDeployment()
  }, [deployment, form, processOptions])

  return {
    canAdvance,
    routeWarning,
    stableVersion: route?.stableVersion,
    createdDeploymentId: deployment.createdDeploymentId,
    current,
    deployStatus: deployment.deployStatus,
    hasMoreProcesses: processOptions.hasMoreProcesses,
    hasMoreVersions: processVersions.hasMoreVersions,
    loadMoreProcesses: processOptions.loadMoreProcesses,
    loadMoreVersions: processVersions.loadMoreVersions,
    processOptions: processOptions.processOptions,
    processesError: processOptions.processesError,
    processesLoading: processOptions.processesLoading,
    processVersions: processVersions.processVersions,
    form,
    formData,
    handleDeploy: deployment.handleDeploy,
    handleProcessSearch: processOptions.handleProcessSearch,
    handleNext,
    handlePrev,
    handleReset,
    handleVersionSearch: processVersions.handleVersionSearch,
    handleVersionSelection: processVersions.handleVersionSelection,
    retryProcesses: processOptions.retryProcesses,
    retryVersions: processVersions.retryVersions,
    reloadRoute: deployment.reloadRoute,
    routeReview: deployment.routeReview,
    selectedAliasPreset,
    selectedVersion,
    selectedStrategy,
    versionsLoading: processVersions.versionsLoading,
    versionsError: processVersions.versionsError,
  }
}

function SelectProcessStep({
  hasMoreProcesses,
  hasMoreVersions,
  loadMoreProcesses,
  loadMoreVersions,
  processOptions,
  processesError,
  processesLoading,
  processVersions,
  form,
  onProcessSearch,
  onVersionSearch,
  onVersionSelection,
  onRetryProcesses,
  onRetryVersions,
  t,
  versionsLoading,
  versionsError,
}: {
  hasMoreProcesses: boolean
  hasMoreVersions: boolean
  loadMoreProcesses: () => void
  loadMoreVersions: () => void
  processOptions: string[]
  processesError: boolean
  processesLoading: boolean
  processVersions: ProcessVersion[]
  form: DeploymentForm
  onProcessSearch: (keyword: string) => void
  onVersionSearch: (prefix: string) => void
  onVersionSelection: (version: string) => void
  onRetryProcesses: () => void
  onRetryVersions: () => void
  t: TFunction
  versionsLoading: boolean
  versionsError: boolean
}) {
  const selectedProcessCode = Form.useWatch('processCode', form)

  return (
    <>
      {processesError && <LoadErrorAlert onRetry={onRetryProcesses} />}
      {versionsError && <LoadErrorAlert onRetry={onRetryVersions} />}
      <Form form={form} layout="vertical">
        <Form.Item
          label={t('deployment.wizard.selectProcessLabel')}
          name="processCode"
          rules={[{ required: true, message: t('deployment.wizard.selectProcessRequired') }]}
        >
          <Select
            placeholder={t('deployment.selectProcessPlaceholder')}
            size="large"
            showSearch
            filterOption={false}
            onSearch={onProcessSearch}
            loading={processesLoading}
            popupRender={(menu) => (
              <>
                {menu}
                {hasMoreProcesses && (
                  <Button block type="text" loading={processesLoading} onClick={loadMoreProcesses}>
                    {t('executions.moreChoices')}
                  </Button>
                )}
              </>
            )}
          >
            {processOptions.map((code) => (
              <Option key={code} value={code}>
                {code}
              </Option>
            ))}
          </Select>
        </Form.Item>

        <Form.Item
          label={t('deployment.version')}
          name="version"
          rules={[{ required: true, message: t('deployment.wizard.versionRequired') }]}
        >
          <Select
            disabled={!selectedProcessCode}
            filterOption={false}
            loading={versionsLoading}
            onSearch={onVersionSearch}
            onChange={onVersionSelection}
            placeholder={t('deployment.wizard.versionPlaceholder')}
            showSearch
            size="large"
            notFoundContent={t('deployment.wizard.noPublishedVersions')}
            popupRender={(menu) => (
              <>
                {menu}
                {hasMoreVersions && (
                  <Button block type="text" loading={versionsLoading} onClick={loadMoreVersions}>
                    {t('executions.moreChoices')}
                  </Button>
                )}
              </>
            )}
          >
            {processVersions.map((version) => (
              <Option key={version.version} value={version.version}>
                {version.version}
              </Option>
            ))}
          </Select>
        </Form.Item>

        <Alert description={t('deployment.wizard.step1.hint')} type="info" showIcon />
      </Form>
    </>
  )
}

function AliasStep({ state, t }: { state: DeploymentWizardState; t: TFunction }) {
  const { form, selectedStrategy, routeWarning, stableVersion } = state
  return (
    <Form form={form} layout="vertical">
      <Form.Item
        label={t('deployment.alias')}
        name="alias"
        extra={
          stableVersion && [t('deployment.wizard.currentStableVersion'), stableVersion].join(' · ')
        }
        rules={[
          { required: true, message: t('deployment.wizard.selectAliasRequired') },
          {
            pattern: /^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/,
            message: t('deployment.wizard.aliasInvalid'),
          },
        ]}
      >
        <AutoComplete
          placeholder={t('deployment.wizard.selectAliasPlaceholder')}
          size="large"
          options={DEPLOYMENT_ALIAS_PRESETS.map((preset) => ({
            value: preset.value,
            label: <div className={styles.aliasName}>{t(preset.labelKey)}</div>,
          }))}
        />
      </Form.Item>

      <Form.Item label={t('deployment.notes')} name="notes">
        <TextArea
          rows={4}
          placeholder={t('deployment.notesPlaceholder')}
          maxLength={200}
          showCount
        />
      </Form.Item>

      <Form.Item label={t('deployment.strategy')} name="strategy" initialValue="all_at_once">
        <Select size="large">
          <Option value="all_at_once">{t('deployment.strategy.all_at_once')}</Option>
          <Option value="canary">{t('deployment.strategy.canary')}</Option>
        </Select>
      </Form.Item>

      {selectedStrategy === 'canary' && (
        <Form.Item
          label={t('deployment.canaryWeightBps')}
          name="canaryWeightBps"
          initialValue={1_000}
          rules={[
            {
              required: true,
              message: t('deployment.canaryRequired'),
            },
            {
              type: 'number',
              min: 1,
              max: 9_999,
              message: t('deployment.canaryRange'),
            },
            {
              validator: (_, value: number | undefined) =>
                value == null || Number.isInteger(value)
                  ? Promise.resolve()
                  : Promise.reject(new Error(t('deployment.canaryInteger'))),
            },
          ]}
        >
          <InputNumber min={1} max={9_999} suffix="bps" style={{ width: '100%' }} size="large" />
        </Form.Item>
      )}

      <Alert
        title={routeWarning ? t(routeWarning) : t('deployment.wizard.step2.warningTitle')}
        description={routeWarning ? undefined : t('deployment.wizard.step2.warningDesc')}
        type="warning"
        showIcon
      />
    </Form>
  )
}

function RoutePreviewDetails({
  review,
  formData,
  t,
}: {
  review: RouteReview
  formData: DeploymentFormValues
  t: TFunction
}) {
  const canary = formData.strategy === 'canary'
  return (
    <>
      <p>
        {t(
          review.outcome
            ? 'deployment.wizard.submittedRoute'
            : 'deployment.wizard.reviewRefreshedRoute'
        )}
      </p>
      {review.route ? (
        <dl className={styles.confirmGrid}>
          <dt>{t('deployment.wizard.currentStableVersion')}</dt>
          <dd>{review.route.stableVersion ?? t('deployment.retiredAlias')}</dd>
          <dt>{t('deployment.wizard.currentCandidateVersion')}</dt>
          <dd>{review.route.candidateVersion ?? t('deployment.wizard.noCandidate')}</dd>
          <dt>{t('deployment.wizard.currentCandidateWeight')}</dt>
          <dd>
            {review.route.candidateWeightBps ?? 0} bps
            {review.route.candidateWeightBps != null &&
              ' (' + review.route.candidateWeightBps / 100 + '%)'}
          </dd>
        </dl>
      ) : (
        <p>{t('deployment.wizard.routeAbsent')}</p>
      )}
      <dl className={styles.confirmGrid}>
        <dt>{t('deployment.wizard.targetStableVersion')}</dt>
        <dd>{canary ? (review.route?.stableVersion ?? '—') : formData.version}</dd>
        <dt>{t('deployment.wizard.targetCandidateVersion')}</dt>
        <dd>{canary ? formData.version : t('deployment.wizard.noCandidate')}</dd>
        <dt>{t('deployment.wizard.targetCandidateWeight')}</dt>
        <dd>{canary ? (formData.canaryWeightBps ?? 1_000) : 0} bps</dd>
      </dl>
    </>
  )
}

const outcomeMessage = {
  COMMITTED: 'deployment.commitPending',
  UNKNOWN: 'deployment.commitUnknown',
  NOT_COMMITTED: 'deployment.wizard.notCommitted',
} as const

function RouteReviewNotice({
  review,
  formData,
  reload,
  t,
}: {
  review: RouteReview
  formData: DeploymentFormValues
  reload: () => Promise<void>
  t: TFunction
}) {
  if (review.state === 'loading') {
    return <Alert type="info" showIcon title={t('deployment.wizard.routeReading')} />
  }
  const reloadButton = (
    <Button onClick={() => void reload()}>{t('deployment.wizard.reloadRoute')}</Button>
  )
  if (review.state !== 'ready') {
    const conflict = review.state === 'conflict'
    return (
      <Alert
        type="warning"
        showIcon
        title={conflict ? t('deployment.wizard.routeConflict') : t('deployment.wizard.routeReview')}
        description={
          conflict
            ? t('deployment.wizard.routeConflictDescription')
            : review.refreshed
              ? t('deployment.wizard.routeReloadFailed')
              : t('deployment.wizard.initialRouteFailed')
        }
        action={reloadButton}
      />
    )
  }

  const { route, outcome, warning } = review
  const revision = route?.revision ?? '0'
  const preview = <RoutePreviewDetails review={review} formData={formData} t={t} />
  if (outcome)
    return (
      <Alert
        type="warning"
        showIcon
        title={t('deployment.wizard.originalRoute', { revision })}
        description={
          <>
            <p>{t(outcomeMessage[outcome])}</p>
            {preview}
          </>
        }
      />
    )
  return (
    <Alert
      type={warning ? 'warning' : 'info'}
      showIcon
      title={t('deployment.wizard.refreshedRouteRevision', { revision })}
      action={warning && reloadButton}
      description={
        <>
          {warning && (
            <p>
              {t(
                warning === 'deployment.needStable'
                  ? 'deployment.wizard.canaryNeedsStable'
                  : warning
              )}
            </p>
          )}
          {preview}
        </>
      }
    />
  )
}

function RouteConfirmation({ state, t }: { state: DeploymentWizardState; t: TFunction }) {
  const review = state.routeReview
  if (!review) return null
  return (
    <>
      <RouteReviewNotice
        review={review}
        formData={state.formData}
        reload={state.reloadRoute}
        t={t}
      />
      {review.state === 'ready' && !review.warning && !review.outcome && (
        <Alert
          title={t('deployment.wizard.readyTitle')}
          description={t('deployment.wizard.readyDesc')}
          type="success"
          showIcon
          icon={<CheckOutlined />}
        />
      )}
    </>
  )
}

function ConfirmStep({ state, t }: { state: DeploymentWizardState; t: TFunction }) {
  return (
    <div>
      <div className={styles.confirmPanel}>
        <h3 className={styles.confirmTitle}>{t('deployment.wizard.confirmTitle')}</h3>
        <dl className={styles.confirmGrid}>
          <dt>{t('deployment.processCode')}</dt>
          <dd>{state.formData.processCode}</dd>
          <dt>{t('deployment.wizard.processType')}</dt>
          <dd>{state.selectedVersion?.modelType}</dd>
          <dt>{t('deployment.version')}</dt>
          <dd>
            <Space wrap>
              {state.formData.version}
              {!isOperateMockMode() && state.formData.processCode && state.formData.version && (
                <PublishedVersionReviewButton
                  processCode={state.formData.processCode}
                  version={state.formData.version}
                />
              )}
            </Space>
          </dd>
          <dt>{t('deployment.alias')}</dt>
          <dd>
            {state.selectedAliasPreset
              ? t(state.selectedAliasPreset.labelKey)
              : state.formData.alias}
          </dd>
          <dt>{t('deployment.strategy')}</dt>
          <dd>{t(`deployment.strategy.${state.formData.strategy ?? 'all_at_once'}`)}</dd>
          {state.formData.strategy === 'canary' && (
            <>
              <dt>{t('deployment.canaryWeightBps')}</dt>
              <dd>
                {state.formData.canaryWeightBps ?? 1_000} bps (
                {(state.formData.canaryWeightBps ?? 1_000) / 100}%)
              </dd>
            </>
          )}
          {state.formData.notes && (
            <>
              <dt>{t('deployment.notes')}</dt>
              <dd>{state.formData.notes}</dd>
            </>
          )}
        </dl>
      </div>

      <RouteConfirmation state={state} t={t} />
    </div>
  )
}

function StepContent({ state, t }: { state: DeploymentWizardState; t: TFunction }) {
  if (state.current === 0) {
    return (
      <SelectProcessStep
        hasMoreProcesses={state.hasMoreProcesses}
        hasMoreVersions={state.hasMoreVersions}
        loadMoreProcesses={state.loadMoreProcesses}
        loadMoreVersions={state.loadMoreVersions}
        processOptions={state.processOptions}
        processesError={state.processesError}
        processesLoading={state.processesLoading}
        processVersions={state.processVersions}
        form={state.form}
        onProcessSearch={state.handleProcessSearch}
        onVersionSearch={state.handleVersionSearch}
        onVersionSelection={state.handleVersionSelection}
        onRetryProcesses={state.retryProcesses}
        onRetryVersions={state.retryVersions}
        t={t}
        versionsLoading={state.versionsLoading}
        versionsError={state.versionsError}
      />
    )
  }

  if (state.current === 1) {
    return <AliasStep state={state} t={t} />
  }

  return <ConfirmStep state={state} t={t} />
}

function WizardActions({
  navigate,
  state,
  stepCount,
  t,
}: {
  navigate: Navigate
  state: DeploymentWizardState
  stepCount: number
  t: TFunction
}) {
  const deploying = state.deployStatus === 'deploying'
  const busy = deploying || state.routeReview?.state === 'loading'
  const routeNeedsReview =
    state.routeReview?.state !== 'ready' || Boolean(state.routeReview.warning)

  return (
    <div className={styles.actions}>
      <Button onClick={() => navigate(ROUTES.OPERATE_DEPLOYMENTS)} disabled={busy}>
        {t('common.cancel')}
      </Button>
      <Space wrap>
        {state.current > 0 && !busy && (
          <Button onClick={state.handlePrev}>{t('common.previous')}</Button>
        )}
        {state.current < stepCount - 1 && (
          <Button
            type="primary"
            disabled={!state.canAdvance}
            onClick={() => {
              void state.handleNext()
            }}
          >
            {t('common.next')}
          </Button>
        )}
        {state.current === stepCount - 1 && (
          <Button
            type="primary"
            onClick={() => {
              void state.handleDeploy()
            }}
            icon={
              deploying ? (
                <LoadingOutlined aria-hidden="true" />
              ) : (
                <RocketOutlined aria-hidden="true" />
              )
            }
            loading={deploying}
            disabled={busy || routeNeedsReview}
          >
            {deploying
              ? t('deployment.wizard.deploying')
              : state.routeReview?.outcome === 'COMMITTED'
                ? t('deployment.wizard.retryReceipt')
                : t('deployment.deploy')}
          </Button>
        )}
      </Space>
    </div>
  )
}

function SuccessResult({
  navigate,
  state,
  t,
}: {
  navigate: Navigate
  state: DeploymentWizardState
  t: TFunction
}) {
  return (
    <div className={styles.wizardPage}>
      <Result
        status="success"
        title={t('deployment.wizard.deploySuccess')}
        subTitle={t('deployment.wizard.deploySuccessDesc', {
          process: state.formData.processCode,
          alias: state.selectedAliasPreset
            ? t(state.selectedAliasPreset.labelKey)
            : state.formData.alias,
        })}
        extra={[
          <Button
            type="primary"
            key="view"
            onClick={() =>
              navigate(
                state.createdDeploymentId
                  ? buildDeploymentDetailPath(state.createdDeploymentId)
                  : ROUTES.OPERATE_DEPLOYMENTS
              )
            }
          >
            {t('deployment.wizard.viewDeployment')}
          </Button>,
          <Button key="new" onClick={state.handleReset}>
            {t('deployment.wizard.continueDeploy')}
          </Button>,
        ]}
      />
    </div>
  )
}

function DeploymentWizard() {
  usePageTitle('pageTitle.operate.deployWizard')
  const [searchParams, setSearchParams] = useSearchParams()
  const handleMissingInitialProcess = useCallback(
    (code: string) => {
      if (searchParams.get('processCode') !== code) return
      const next = new URLSearchParams(searchParams)
      next.delete('processCode')
      next.delete('version')
      setSearchParams(next, { replace: true })
    },
    [searchParams, setSearchParams]
  )
  const processCode = searchParams.get('processCode') ?? undefined
  const version = searchParams.get('version') ?? undefined
  return (
    <DeploymentSession
      key={JSON.stringify([processCode, version])}
      processCode={processCode}
      version={version}
      onMissingProcess={handleMissingInitialProcess}
    />
  )
}

// A different link starts a new form and cannot reuse a previous deployment intent.
function DeploymentSession({
  processCode,
  version,
  onMissingProcess,
}: {
  processCode?: string
  version?: string
  onMissingProcess: (code: string) => void
}) {
  const navigate = useNavigate()
  const { t } = useTranslation()
  const state = useDeploymentWizardState(processCode, version, onMissingProcess, t)
  const steps = useMemo(() => createSteps(t), [t])

  if (state.deployStatus === 'success') {
    return <SuccessResult navigate={navigate} state={state} t={t} />
  }

  return (
    <div className={styles.wizardPage}>
      <PageHeader
        title={t('deployment.wizard.title')}
        subtitle={t('deployment.wizard.subtitle')}
        eyebrow={t('nav.operate')}
        accent="operate"
        compact
      />
      <Steps current={state.current} items={steps} size="small" className={styles.steps} />
      <div className={styles.stepContent}>
        <StepContent state={state} t={t} />
      </div>
      <WizardActions navigate={navigate} state={state} stepCount={steps.length} t={t} />
    </div>
  )
}

export default DeploymentWizard
