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

import { createDeployment, getDeploymentRoute } from '@/operate/api/deployments'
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
import { createUniqueId } from '@/shared/identifiers'
import { buildDeploymentDetailPath, ROUTES } from '@/shared/navigation/routes'

import styles from './DeploymentWizard.module.css'

const { Option } = Select
const { TextArea } = Input

type DeployStatus = 'idle' | 'deploying' | 'success' | 'failed'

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

interface RouteRecovery {
  fingerprint: string
  state: 'required' | 'loading' | 'ready'
  route?: DeploymentRoute
  failed?: boolean
}

interface DeploymentWizardState {
  canAdvance: boolean
  routeWarning?: string
  stableVersion?: string
  createdDeploymentId: string | undefined
  current: number
  deployStatus: DeployStatus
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
  retryProcesses: () => void
  retryVersions: () => void
  reloadRoute: () => Promise<void>
  routeRecovery: RouteRecovery | undefined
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

function createDeploymentRequest(
  formData: DeploymentFormValues,
  expectedRouteRevision: string,
  idempotencyKey: string
): DeploymentRequest {
  const processCode = formData.processCode
  if (!processCode || !formData.version || !formData.alias) {
    throw new Error('Deployment form is incomplete')
  }
  return {
    processCode,
    version: formData.version,
    alias: formData.alias,
    strategy: formData.strategy ?? 'all_at_once',
    expectedRouteRevision,
    idempotencyKey,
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
  const processKeyword = useDebounce(processSearch, 300)
  const requestGeneration = useRef(0)

  const loadProcesses = useCallback(async () => {
    const generation = ++requestGeneration.current
    try {
      setProcessesLoading(true)
      setProcessesError(false)
      const response = await listPublishedProcesses({
        limit: 100,
        codePrefix: processKeyword || undefined,
      })
      const pinnedCode = selectedProcessCode ?? initialProcessCode
      if (!pinnedCode || response.codes.includes(pinnedCode)) {
        if (generation === requestGeneration.current) setProcessOptions([...response.codes])
        return
      }
      const selected = await listPublishedProcesses({ codePrefix: pinnedCode, limit: 1 })
      if (generation === requestGeneration.current) {
        if (selected.codes.includes(pinnedCode)) setProcessOptions([pinnedCode, ...response.codes])
        else {
          setProcessOptions([...response.codes])
          onMissingSelection(pinnedCode)
        }
      }
    } catch {
      if (generation === requestGeneration.current) setProcessesError(true)
    } finally {
      if (generation === requestGeneration.current) setProcessesLoading(false)
    }
  }, [initialProcessCode, onMissingSelection, processKeyword, selectedProcessCode])

  useEffect(() => {
    void loadProcesses()
    return () => {
      requestGeneration.current += 1
    }
  }, [loadProcesses])

  return {
    processOptions,
    processesError,
    processesLoading,
    handleProcessSearch: setProcessSearch,
    resetProcessSearch: () => setProcessSearch(''),
    retryProcesses: () => void loadProcesses(),
  }
}

function useProcessVersions(
  form: DeploymentForm,
  selectedProcessCode: string | undefined,
  initialProcessCode?: string,
  initialVersion?: string
) {
  const pendingSelection = useRef(initialVersion)
  const [processVersions, setProcessVersions] = useState<ProcessVersion[]>([])
  const [versionsLoading, setVersionsLoading] = useState(false)
  const [versionsError, setVersionsError] = useState(false)
  const [versionRefresh, setVersionRefresh] = useState(0)
  const [versionSearch, setVersionSearch] = useState('')
  const versionPrefix = useDebounce(versionSearch, 300)

  useEffect(() => {
    form.setFields([{ name: 'version', value: undefined, errors: [] }])
    setProcessVersions([])
    setVersionsLoading(false)
    setVersionSearch('')
  }, [form, selectedProcessCode])

  useEffect(() => {
    if (!selectedProcessCode) return
    let active = true
    setVersionsLoading(true)
    setVersionsError(false)
    void listProcessVersions(selectedProcessCode, {
      limit: 100,
      versionPrefix: versionPrefix || undefined,
    })
      .then((response) => {
        if (!active) return
        setProcessVersions(response.data)
        const requested = pendingSelection.current
        pendingSelection.current = undefined
        if (
          requested &&
          selectedProcessCode === initialProcessCode &&
          !versionPrefix &&
          response.data.some(
            (item) => item.processCode === selectedProcessCode && item.version === requested
          )
        ) {
          form.setFieldValue('version', requested)
        }
      })
      .catch(() => {
        if (active) setVersionsError(true)
      })
      .finally(() => {
        if (active) setVersionsLoading(false)
      })
    return () => {
      active = false
    }
  }, [selectedProcessCode, versionPrefix, versionRefresh, initialProcessCode, form])

  return {
    processVersions,
    handleVersionSearch: setVersionSearch,
    retryVersions: () => setVersionRefresh((value) => value + 1),
    versionsError,
    versionsLoading,
  }
}

function isRouteRevisionConflict(error: unknown): boolean {
  return (
    isAxiosError(error) &&
    error.response?.status === 409 &&
    parseProblemDetail(error.response.data)?.code === 'CONCURRENT_MODIFICATION'
  )
}

function useDeploymentSubmission(formData: DeploymentFormValues, t: TFunction) {
  const { message } = App.useApp()
  const [deployStatus, setDeployStatus] = useState<DeployStatus>('idle')
  const [createdDeploymentId, setCreatedDeploymentId] = useState<string>()
  const [routeRecovery, setRouteRecovery] = useState<RouteRecovery>()
  const submission = useRef<{ fingerprint: string; request: DeploymentRequest } | null>(null)
  const submitting = useRef(false)
  const active = useRef(true)
  const fingerprint =
    formData.processCode && formData.version && formData.alias
      ? JSON.stringify(createDeploymentRequest(formData, '0', ''))
      : undefined
  const recovery = routeRecovery?.fingerprint === fingerprint ? routeRecovery : undefined

  useEffect(() => {
    active.current = true
    return () => {
      active.current = false
    }
  }, [])

  const handleDeploy = useCallback(async () => {
    if (submitting.current || (recovery && recovery.state !== 'ready')) return
    submitting.current = true
    setDeployStatus('deploying')
    let submitted = false
    try {
      const fields = createDeploymentRequest(formData, '0', '')
      const fingerprint = JSON.stringify(fields)
      if (submission.current?.fingerprint !== fingerprint) {
        const route = await getDeploymentRoute(fields.processCode, fields.alias)
        if (!active.current) return
        submission.current = {
          fingerprint,
          request: {
            ...fields,
            expectedRouteRevision: route?.revision ?? '0',
            idempotencyKey: createUniqueId(),
          },
        }
      }
      // An uncertain response must replay the exact body, including the original CAS revision.
      setRouteRecovery(undefined)
      submitted = true
      const deployment = await createDeployment(submission.current.request)
      if (!active.current) return
      setCreatedDeploymentId(deployment.id)
      setDeployStatus('success')
    } catch (error) {
      if (!active.current) return
      setDeployStatus('failed')
      if (submitted && isRouteRevisionConflict(error) && submission.current) {
        setRouteRecovery({ fingerprint: submission.current.fingerprint, state: 'required' })
      }
      message.error(t('deployment.wizard.deployFailed'))
    } finally {
      submitting.current = false
    }
  }, [formData, message, recovery, t])

  const reloadRoute = useCallback(async () => {
    const original = submission.current
    if (submitting.current || !original || recovery?.state !== 'required') return
    submitting.current = true
    setRouteRecovery({ fingerprint: original.fingerprint, state: 'loading' })
    try {
      const route = await getDeploymentRoute(original.request.processCode, original.request.alias)
      if (!active.current || submission.current !== original) return
      // Re-reading only prepares a new intent; a separate Deploy click confirms it.
      submission.current = {
        fingerprint: original.fingerprint,
        request: {
          ...original.request,
          expectedRouteRevision: route?.revision ?? '0',
          idempotencyKey: createUniqueId(),
        },
      }
      setRouteRecovery({ fingerprint: original.fingerprint, state: 'ready', route })
      setDeployStatus('idle')
    } catch {
      if (!active.current) return
      // Preserve the original intent when the authoritative route could not be read.
      setRouteRecovery({ fingerprint: original.fingerprint, state: 'required', failed: true })
    } finally {
      submitting.current = false
    }
  }, [recovery])

  const resetDeployment = useCallback(() => {
    setCreatedDeploymentId(undefined)
    setDeployStatus('idle')
    setRouteRecovery(undefined)
    submission.current = null
  }, [])

  return {
    createdDeploymentId,
    deployStatus,
    handleDeploy,
    reloadRoute,
    resetDeployment,
    routeRecovery: recovery,
  }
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
  const inspectRoute = current === 1 && alias && selectedProcessCode && isOperateMockMode()
  const route = inspectRoute ? getMockDeploymentRoute(selectedProcessCode, alias) : undefined
  const routeWarning = inspectRoute
    ? deploymentWarning(route, selectedStrategy, formData.version)
    : undefined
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

  const selectedVersion = useMemo(
    () => processVersions.processVersions.find((version) => version.version === formData.version),
    [formData.version, processVersions.processVersions]
  )
  const selectedAliasPreset = formData.alias ? getDeploymentAliasPreset(formData.alias) : undefined
  const deployment = useDeploymentSubmission(formData, t)
  const advancing = useRef(false)
  const handleNext = useCallback(async () => {
    if (advancing.current) return
    advancing.current = true
    try {
      const values = await validatedStepValues(form)
      if (!values) return
      setFormData((previous) => ({ ...previous, ...values }))
      setCurrent((step) => step + 1)
    } finally {
      advancing.current = false
    }
  }, [form])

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
    retryProcesses: processOptions.retryProcesses,
    retryVersions: processVersions.retryVersions,
    reloadRoute: deployment.reloadRoute,
    routeRecovery: deployment.routeRecovery,
    selectedAliasPreset,
    selectedVersion,
    selectedStrategy,
    versionsLoading: processVersions.versionsLoading,
    versionsError: processVersions.versionsError,
  }
}

function SelectProcessStep({
  processOptions,
  processesError,
  processesLoading,
  processVersions,
  form,
  onProcessSearch,
  onVersionSearch,
  onRetryProcesses,
  onRetryVersions,
  t,
  versionsLoading,
  versionsError,
}: {
  processOptions: string[]
  processesError: boolean
  processesLoading: boolean
  processVersions: ProcessVersion[]
  form: DeploymentForm
  onProcessSearch: (keyword: string) => void
  onVersionSearch: (prefix: string) => void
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
            placeholder={t('deployment.wizard.versionPlaceholder')}
            showSearch
            size="large"
            notFoundContent={t('deployment.wizard.noPublishedVersions')}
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

function RouteRecoveryNotice({
  recovery,
  reload,
  t,
}: {
  recovery: RouteRecovery
  reload: () => Promise<void>
  t: TFunction
}) {
  if (recovery.state !== 'ready') {
    return (
      <Alert
        type="warning"
        showIcon
        title={t('deployment.wizard.routeConflict')}
        description={t(
          recovery.failed
            ? 'deployment.wizard.routeReloadFailed'
            : 'deployment.wizard.routeConflictDescription'
        )}
        action={
          <Button
            loading={recovery.state === 'loading'}
            disabled={recovery.state === 'loading'}
            onClick={() => void reload()}
          >
            {t('deployment.wizard.reloadRoute')}
          </Button>
        }
      />
    )
  }

  return (
    <Alert
      type="info"
      showIcon
      title={t('deployment.wizard.refreshedRouteRevision', {
        revision: recovery.route?.revision ?? '0',
      })}
      description={
        <>
          <p>{t('deployment.wizard.reviewRefreshedRoute')}</p>
          {recovery.route ? (
            <dl className={styles.confirmGrid}>
              <dt>{t('deployment.wizard.currentStableVersion')}</dt>
              <dd>{recovery.route.stableVersion ?? t('deployment.retiredAlias')}</dd>
              <dt>{t('deployment.wizard.currentCandidateVersion')}</dt>
              <dd>{recovery.route.candidateVersion ?? t('deployment.wizard.noCandidate')}</dd>
            </dl>
          ) : (
            <p>{t('deployment.wizard.routeAbsent')}</p>
          )}
        </>
      }
    />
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
          <dd>{state.formData.version}</dd>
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

      {state.routeRecovery && (
        <RouteRecoveryNotice recovery={state.routeRecovery} reload={state.reloadRoute} t={t} />
      )}
      {(!state.routeRecovery || state.routeRecovery.state === 'ready') && (
        <Alert
          title={t('deployment.wizard.readyTitle')}
          description={t('deployment.wizard.readyDesc')}
          type="success"
          showIcon
          icon={<CheckOutlined />}
        />
      )}
    </div>
  )
}

function StepContent({ state, t }: { state: DeploymentWizardState; t: TFunction }) {
  if (state.current === 0) {
    return (
      <SelectProcessStep
        processOptions={state.processOptions}
        processesError={state.processesError}
        processesLoading={state.processesLoading}
        processVersions={state.processVersions}
        form={state.form}
        onProcessSearch={state.handleProcessSearch}
        onVersionSearch={state.handleVersionSearch}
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
  const readingRoute = state.routeRecovery?.state === 'loading'
  const routeNeedsReview = state.routeRecovery && state.routeRecovery.state !== 'ready'

  return (
    <div className={styles.actions}>
      <Space>
        {state.current > 0 && !deploying && !readingRoute && (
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
            disabled={deploying || readingRoute || !!routeNeedsReview}
          >
            {deploying ? t('deployment.wizard.deploying') : t('deployment.deploy')}
          </Button>
        )}
        <Button
          onClick={() => navigate(ROUTES.OPERATE_DEPLOYMENTS)}
          disabled={deploying || readingRoute}
        >
          {t('common.cancel')}
        </Button>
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
      <Steps current={state.current} items={steps} className={styles.steps} />
      <div className={styles.stepContent}>
        <StepContent state={state} t={t} />
      </div>
      <WizardActions navigate={navigate} state={state} stepCount={steps.length} t={t} />
    </div>
  )
}

export default DeploymentWizard
