import { Button, Space } from 'antd'
import { isAxiosError } from 'axios'
import type { TFunction } from 'i18next'
import { useTranslation } from 'react-i18next'
import { useNavigate } from 'react-router-dom'

import type { ProcessModelType } from '@/shared/contracts'
import { openDesignerFromOperateProcessCode } from '@/shared/navigation/designerNavigation'
import {
  parsePublicationDiagnosticTarget,
  type PublicationDiagnosticTarget,
} from '@/shared/navigation/publicationDiagnostic'

import { publicationDiagnosticTargets } from './publicationDiagnosticTargets'

export interface PublicationFailure {
  projectionPending?: boolean
  processCode: string
  messages: string[]
  locations?: PublicationDiagnosticTarget[]
}

function preflightDiagnosticMessage(item: object, t: TFunction): string | undefined {
  const diagnostic: unknown = Reflect.get(item, 'diagnostic')
  if (!diagnostic || typeof diagnostic !== 'object') return
  const problemCode: unknown = Reflect.get(diagnostic, 'problemCode')
  const safeMessage: unknown = Reflect.get(diagnostic, 'safeMessage')
  if (
    typeof problemCode !== 'string' ||
    !problemCode.trim() ||
    typeof safeMessage !== 'string' ||
    !safeMessage.trim()
  )
    return
  const nodeId: unknown = Reflect.get(diagnostic, 'nodeId')
  const fieldPath: unknown = Reflect.get(diagnostic, 'fieldPath')
  const location = [
    typeof nodeId === 'string' && nodeId.trim() ? t('process.preflightNode', { nodeId }) : '',
    typeof fieldPath === 'string' && fieldPath.trim()
      ? t('process.preflightField', { fieldPath })
      : '',
  ].filter(Boolean)
  return [`[${problemCode}] ${safeMessage}`, ...location].join(' · ')
}

function publicationMessages(
  error: unknown,
  t: TFunction,
  fallback = t('process.publishError')
): string[] {
  if (!isAxiosError(error)) return [fallback]
  const body: unknown = error.response?.data
  if (!body || typeof body !== 'object') return [fallback]
  const nextSteps =
    Reflect.get(body, 'code') === 'PROCESS_PREFLIGHT_FAILED'
      ? [t('process.preflightNextSteps')]
      : []
  const preflight: unknown = Reflect.get(body, 'preflight')
  if (preflight && typeof preflight === 'object') {
    const items: unknown = Reflect.get(preflight, 'items')
    if (Array.isArray(items)) {
      const messages = items.flatMap((item: unknown) => {
        if (!item || typeof item !== 'object' || Reflect.get(item, 'status') === 'PASS') return []
        const message: unknown = Reflect.get(item, 'message')
        const diagnostic = preflightDiagnosticMessage(item, t)
        return [
          ...(typeof message === 'string' && message.trim() ? [message] : []),
          ...(diagnostic ? [diagnostic] : []),
        ]
      })
      if (messages.length) return [...messages, ...nextSteps]
    }
  }
  const detail: unknown = Reflect.get(body, 'detail')
  return [typeof detail === 'string' && detail.trim() ? detail : fallback, ...nextSteps]
}

export function publicationFailureFor(
  error: unknown,
  processCode: string,
  revision: string,
  t: TFunction
): PublicationFailure {
  const problem: unknown = isAxiosError(error) ? error.response?.data : undefined
  if (
    problem &&
    typeof problem === 'object' &&
    Reflect.get(problem, 'code') === 'ARTIFACT_PROJECTION_FAILED' &&
    Reflect.get(problem, 'commitOutcome') === 'COMMITTED'
  ) {
    return { processCode, projectionPending: true, messages: [t('process.projectionRetry')] }
  }
  const locations = publicationDiagnosticTargets(error, processCode, revision)
  return {
    processCode,
    messages: publicationMessages(error, t),
    ...(locations.length ? { locations } : {}),
  }
}

function dependencyMessage(problem: object, t: TFunction) {
  const code: unknown = Reflect.get(problem, 'dependencyCode')
  const version: unknown = Reflect.get(problem, 'dependencyVersion')
  if (typeof code !== 'string' || !code.trim()) return []
  const dependency = typeof version === 'string' && version.trim() ? `${code}@${version}` : code
  return [t('publicationCheck.dependency', { dependency })]
}

function isFailedPreflight(problem: object, processCode: string): boolean {
  const report: unknown = Reflect.get(problem, 'preflight')
  return (
    !!report &&
    typeof report === 'object' &&
    Reflect.get(report, 'code') === processCode &&
    Reflect.get(report, 'overallStatus') === 'FAIL'
  )
}

/** Only attach a call-site location when the service confirms the exact draft snapshot. */
export function previewFailureFor(
  error: unknown,
  processCode: string,
  revision: string,
  t: TFunction
): PublicationFailure {
  const fallback = t('publicationCheck.unverified')
  const failure = (message: string) => ({ processCode, messages: [message] })
  if (!isAxiosError(error)) return failure(fallback)
  const status = error.response?.status
  const problem: unknown = error.response?.data
  if (!problem || typeof problem !== 'object') return failure(fallback)
  const problemCode: unknown = Reflect.get(problem, 'code')
  if (status === 501 && problemCode === 'PUBLICATION_PREVIEW_UNAVAILABLE')
    return failure(t('publicationCheck.unsupported'))
  if (status === 409 && problemCode === 'PROCESS_REVISION_CONFLICT')
    return failure(t('publicationCheck.stale'))
  if (status !== 422) return failure(fallback)
  if (problemCode === 'PROCESS_PREFLIGHT_FAILED') {
    if (!isFailedPreflight(problem, processCode)) return failure(fallback)
    return {
      processCode,
      messages: publicationMessages(error, t, fallback),
      locations: publicationDiagnosticTargets(error, processCode, revision),
    }
  }
  return callFailureFor(problem, processCode, revision, t)
}

function callFailureFor(
  problem: object,
  processCode: string,
  revision: string,
  t: TFunction
): PublicationFailure {
  const problemCode: unknown = Reflect.get(problem, 'code')
  if (
    (problemCode !== 'PUBLICATION_EXACT_VERSION_REQUIRED' &&
      problemCode !== 'PUBLICATION_DEPENDENCY_NOT_FOUND') ||
    Reflect.get(problem, 'processCode') !== processCode ||
    Reflect.get(problem, 'revision') !== revision
  )
    return { processCode, messages: [t('publicationCheck.unverified')] }
  const location = parsePublicationDiagnosticTarget({
    processCode,
    revision,
    problemCode,
    nodeId: Reflect.get(problem, 'nodeId'),
  })
  return {
    processCode,
    messages: [
      problemCode === 'PUBLICATION_EXACT_VERSION_REQUIRED'
        ? t('publicationCheck.exactVersion')
        : t('publicationCheck.missingDependency'),
      ...dependencyMessage(problem, t),
    ],
    locations: location ? [location] : [],
  }
}

export function PublicationDiagnostics({
  failure,
  modelType,
}: {
  failure: PublicationFailure
  modelType?: ProcessModelType
}) {
  const { t } = useTranslation()
  const navigate = useNavigate()
  return (
    <>
      <ul>
        {failure.messages.map((diagnostic, index) => (
          <li key={index}>{diagnostic}</li>
        ))}
      </ul>
      {failure.locations?.length ? (
        <Space wrap>
          {failure.locations.map((target) => (
            <Button
              key={JSON.stringify([target.nodeId, target.problemCode, target.fieldPath])}
              size="small"
              onClick={() =>
                openDesignerFromOperateProcessCode(
                  navigate,
                  { processCode: target.processCode, modelType },
                  { state: { publicationDiagnostic: target } }
                )
              }
            >
              {t('process.preflightLocate', { nodeId: target.nodeId })}
            </Button>
          ))}
        </Space>
      ) : null}
    </>
  )
}
