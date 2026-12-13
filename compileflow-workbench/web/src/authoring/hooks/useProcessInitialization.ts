import { App } from 'antd'
import type { MessageInstance } from 'antd/es/message/interface'
import type { TFunction } from 'i18next'
import { useCallback, useEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useNavigate } from 'react-router-dom'

import { useAppDispatch, useAppSelector } from '@/app/hooks'
import type { AppDispatch } from '@/app/store'
import type { ProcessModelType } from '@/shared/contracts'
import { toError } from '@/shared/errors'
import {
  type DesignerEntryDescriptor,
  openDesignerFromWorkspaceProcess,
} from '@/shared/navigation/designerNavigation'
import { ROUTES } from '@/shared/navigation/routes'

import {
  createProcess,
  loadProcess,
  loadOperateProcess,
  selectCurrentProcess,
  selectOperateBinding,
} from '../designer/store/editorSlice'

type ProcessInitStatus = 'loading' | 'ready' | 'error'

interface LearnExamplePayload {
  processXml: string
  processName?: string
  modelType: ProcessModelType
  exampleId: string
}

export interface ProcessInitOptions {
  entryPayload: DesignerEntryDescriptor
  onExampleCreated?: (exampleId: string, documentId: string) => void
}

export interface ProcessInitState {
  status: ProcessInitStatus
  errorMessage: string | null
  /** Suggested exit route for the error Result back action; never auto-navigated. */
  exitRoute: string | null
  retry: () => void
}

interface CancellationToken {
  value: boolean
  abortCurrentLoad: (() => void) | null
}

interface AbortableLoad<T> {
  abort: (reason?: string) => void
  unwrap: () => Promise<T>
}

async function awaitAbortableLoad<T>(
  cancelled: CancellationToken,
  load: AbortableLoad<T>
): Promise<T> {
  const abort = () => load.abort('Designer initialization changed')
  cancelled.abortCurrentLoad = abort
  try {
    return await load.unwrap()
  } finally {
    if (cancelled.abortCurrentLoad === abort) {
      cancelled.abortCurrentLoad = null
    }
  }
}

interface ProcessInitRuntime {
  dispatch: AppDispatch
  messageApi: MessageInstance
  openCreatedProcess: (flow: { id: string; type: ProcessModelType }) => void
  t: TFunction
  markFailed: (errorMsg: string, navigateTo?: string) => void
}

interface ProcessInitRequest extends ProcessInitRuntime, ProcessInitOptions {
  cancelled: CancellationToken
  setReady: () => void
}

async function resolveExampleById(id: string, t: TFunction): Promise<LearnExamplePayload> {
  const { getExample } = await import('@/shared/api/examples')
  const example = await getExample(id)
  if (!example.code?.trim()) {
    throw new Error(t('designer.flowInit.exampleMissingXml'))
  }

  return {
    exampleId: example.id,
    processXml: example.code,
    processName: example.name,
    modelType: example.modelType,
  }
}

async function loadFromExampleId(request: ProcessInitRequest): Promise<void> {
  const { cancelled, dispatch, entryPayload, markFailed, messageApi, t } = request
  if (cancelled.value) return
  if (!entryPayload.exampleId) {
    markFailed(t('designer.flowInit.invalidEntry'), ROUTES.LEARN_EXAMPLES)
    return
  }

  try {
    const example = await resolveExampleById(entryPayload.exampleId, t)
    if (cancelled.value) return

    const creation = dispatch(
      createProcess({
        definition: example.processXml,
        type: example.modelType,
        name: example.processName || t('designer.flow.exampleName'),
      })
    )
    const flow = await awaitAbortableLoad(cancelled, creation)

    if (cancelled.value) return

    messageApi.success(
      t('designer.flowInit.exampleLoaded', { name: example.processName || example.exampleId })
    )
    if (
      example.exampleId === entryPayload.exampleId &&
      example.modelType.toLowerCase() === entryPayload.modelType
    ) {
      request.onExampleCreated?.(example.exampleId, creation.requestId)
    }
    request.openCreatedProcess(flow.flow)
  } catch (err: unknown) {
    if (!cancelled.value) {
      const msg = toError(err, t('designer.flowInit.exampleCheckData')).message
      messageApi.error(t('designer.flowInit.exampleLoadFailed', { message: msg }))
      markFailed(t('designer.flowInit.exampleLoadFailed', { message: msg }), ROUTES.LEARN_EXAMPLES)
    }
  }
}

async function loadFromIndexedDb(request: ProcessInitRequest): Promise<void> {
  const { cancelled, dispatch, entryPayload, markFailed, messageApi, setReady, t } = request
  if (cancelled.value) return
  if (!entryPayload.processId) {
    markFailed(t('designer.flowInit.invalidEntry'), ROUTES.BUILD)
    return
  }
  try {
    await awaitAbortableLoad(cancelled, dispatch(loadProcess(entryPayload.processId)))
    if (cancelled.value) return
    setReady()
  } catch (err: unknown) {
    if (!cancelled.value) {
      const msg = toError(err, t('designer.flowInit.flowNotFound')).message
      messageApi.error(msg)
      markFailed(msg, ROUTES.BUILD)
    }
  }
}

async function createProcessFromTemplate(request: ProcessInitRequest): Promise<void> {
  const { cancelled, dispatch, entryPayload, markFailed, messageApi, t } = request
  if (cancelled.value) return
  if (!entryPayload.templateId) {
    markFailed(t('designer.flowInit.invalidEntry'), ROUTES.BUILD)
    return
  }
  try {
    const { loadDesignerTemplate } = await import('../designer/api/builtInTemplates')
    if (cancelled.value) return
    const template = await loadDesignerTemplate(entryPayload.templateId)
    if (cancelled.value) return
    if (!template) {
      throw new Error(t('designer.flowInit.templateNotFound', { id: entryPayload.templateId }))
    }
    const templateNameKey = `workspace.template.${template.id}.name`
    const translatedTemplateName = t(templateNameKey)
    const localizedTemplateName =
      translatedTemplateName === templateNameKey ? template.name : translatedTemplateName
    const newProcess = await awaitAbortableLoad(
      cancelled,
      dispatch(
        createProcess({
          type: template.type,
          name: t('designer.flowInit.templateFrom', { name: localizedTemplateName }),
          definition: template.content,
        })
      )
    )

    if (cancelled.value) return

    messageApi.success(t('designer.flowInit.templateCreated', { name: localizedTemplateName }))
    request.openCreatedProcess(newProcess.flow)
  } catch (err: unknown) {
    if (!cancelled.value) {
      const msg = toError(err, t('designer.flowInit.templateLoadFailed')).message
      messageApi.error(msg)
      markFailed(msg, ROUTES.BUILD)
    }
  }
}

async function createNewProcess(request: ProcessInitRequest): Promise<void> {
  const { cancelled, dispatch, entryPayload, markFailed, messageApi, t } = request
  if (cancelled.value) return
  const runtimeType = entryPayload.modelType === 'bpmn' ? 'BPMN' : 'TBBPM'
  try {
    const flow = await awaitAbortableLoad(
      cancelled,
      dispatch(
        createProcess({
          type: runtimeType,
          name: t('designer.flow.defaultName', { type: runtimeType }),
        })
      )
    )

    if (cancelled.value) return

    request.openCreatedProcess(flow.flow)
  } catch {
    if (!cancelled.value) {
      const msg = t('designer.flowInit.createFailed')
      messageApi.error(msg)
      markFailed(msg, ROUTES.BUILD)
    }
  }
}

async function loadFromOperateProcessCode(request: ProcessInitRequest): Promise<void> {
  const { cancelled, dispatch, entryPayload, markFailed, messageApi, setReady, t } = request
  if (cancelled.value) return
  if (!entryPayload.processCode) {
    markFailed(t('designer.flowInit.invalidEntry'), ROUTES.OPERATE_PROCESSES)
    return
  }

  try {
    const result = await awaitAbortableLoad(
      cancelled,
      dispatch(loadOperateProcess(entryPayload.processCode))
    )

    if (cancelled.value) return

    messageApi.success(t('designer.flowInit.operateLoaded', { name: result.flow.name }))
    setReady()
  } catch (err: unknown) {
    if (!cancelled.value) {
      const msg = toError(err, t('designer.flowInit.operateLoadFailedGeneric')).message
      messageApi.error(t('designer.flowInit.operateLoadFailed', { message: msg }))
      markFailed(
        t('designer.flowInit.operateLoadFailed', { message: msg }),
        ROUTES.OPERATE_PROCESSES
      )
    }
  }
}

async function runProcessInitialization(request: ProcessInitRequest): Promise<void> {
  const { entryPayload } = request
  switch (entryPayload.source) {
    case 'operateProcessCode':
      await loadFromOperateProcessCode(request)
      break
    case 'example':
      await loadFromExampleId(request)
      break
    case 'workspaceProcess':
      await loadFromIndexedDb(request)
      break
    case 'template':
      await createProcessFromTemplate(request)
      break
    case 'new':
      await createNewProcess(request)
      break
  }
}

export const useProcessInitialization = ({
  entryPayload,
  onExampleCreated,
}: ProcessInitOptions): ProcessInitState => {
  const { t } = useTranslation()
  const { source, processId, modelType, templateId, exampleId, processCode } = entryPayload
  const dispatch = useAppDispatch()
  const currentProcess = useAppSelector(selectCurrentProcess)
  const operateBinding = useAppSelector(selectOperateBinding)
  const navigate = useNavigate()
  const { message: messageApi } = App.useApp()

  const [retryToken, setRetryToken] = useState(0)
  const requestKey = JSON.stringify([
    source,
    processId,
    modelType,
    templateId,
    exampleId,
    processCode,
    retryToken,
  ])
  const [initialization, setInitialization] = useState<
    (Omit<ProcessInitState, 'retry'> & { requestKey: string }) | null
  >(null)
  const retry = useCallback(() => setRetryToken((value) => value + 1), [])
  const createdProcessId = useRef<string | null>(null)

  const markFailed = useCallback(
    (errorMsg: string, navigateTo?: string) => {
      // Keep the designer error Result mounted so Retry stays reachable.
      // Callers may supply navigateTo as the preferred Back destination only.
      setInitialization({
        requestKey,
        status: 'error',
        errorMessage: errorMsg,
        exitRoute: navigateTo ?? null,
      })
    },
    [requestKey]
  )

  const latestRuntime = useRef({
    entryPayload,
    onExampleCreated,
    currentProcess,
    operateBinding,
    messageApi,
    navigate,
    t,
  })
  latestRuntime.current = {
    entryPayload,
    onExampleCreated,
    currentProcess,
    operateBinding,
    messageApi,
    navigate,
    t,
  }

  useEffect(() => {
    const cancelled: CancellationToken = { value: false, abortCurrentLoad: null }
    const runtime = latestRuntime.current
    const setReady = () =>
      setInitialization({ requestKey, status: 'ready', errorMessage: null, exitRoute: null })
    // Only the URL replacement following this session's creation may adopt Redux content.
    // Opening a workspace draft always starts from its persisted revision.
    const openingCreatedProcess =
      runtime.entryPayload.source === 'workspaceProcess' &&
      runtime.entryPayload.processId === createdProcessId.current &&
      runtime.operateBinding === null &&
      runtime.entryPayload.processId === runtime.currentProcess?.id &&
      runtime.entryPayload.modelType === runtime.currentProcess.type.toLowerCase()
    createdProcessId.current = null
    if (openingCreatedProcess) {
      setReady()
      return
    }

    const run = async () => {
      if (cancelled.value) return
      setInitialization({ requestKey, status: 'loading', errorMessage: null, exitRoute: null })

      try {
        await runProcessInitialization({
          cancelled,
          dispatch,
          entryPayload: runtime.entryPayload,
          onExampleCreated: runtime.onExampleCreated,
          markFailed,
          messageApi: runtime.messageApi,
          openCreatedProcess: (flow) => {
            createdProcessId.current = flow.id
            openDesignerFromWorkspaceProcess(
              runtime.navigate,
              { processId: flow.id, modelType: flow.type },
              { replace: true }
            )
          },
          setReady,
          t: runtime.t,
        })
      } catch {
        if (!cancelled.value) {
          const message = runtime.t('designer.flowInit.errorGeneric')
          runtime.messageApi.error(message)
          markFailed(message, ROUTES.BUILD)
        }
      }
    }

    void run()

    return () => {
      cancelled.value = true
      cancelled.abortCurrentLoad?.()
      cancelled.abortCurrentLoad = null
    }
  }, [requestKey, dispatch, markFailed])

  // A changed entry is loading immediately, before its initialization effect starts.
  if (initialization?.requestKey !== requestKey) {
    return { status: 'loading', errorMessage: null, exitRoute: null, retry }
  }
  return {
    status: initialization.status,
    errorMessage: initialization.errorMessage,
    exitRoute: initialization.exitRoute,
    retry,
  }
}
