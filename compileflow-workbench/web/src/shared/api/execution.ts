import { z } from 'zod'

import apiClient from '@/shared/api/client'
import { handleApiError } from '@/shared/api/errorHandler'
import { executionJsonBody, executionJsonResponse } from '@/shared/api/executionJson'
import { decimalLongSchema } from '@/shared/contracts/decimalLong'
import type {
  ExecutionResponse,
  PreviewExecutionDocument,
  PreviewExecutionRequest,
} from '@/shared/contracts/executionContract'

export const executionCapabilitiesSchema = z.object({
  target: z.enum(['PROCESS', 'DURABLE']),
  environment: z.enum(['PRODUCTION', 'PREVIEW']),
  admissionEnabled: z.boolean(),
  previewEnabled: z.boolean(),
  resultsEnabled: z.boolean(),
  operatorEnabled: z.boolean(),
  routeCompletion: z.enum(['AUTHORITY_VISIBLE', 'LOCAL_EXECUTABLE']),
})
export type ExecutionCapabilities = z.infer<typeof executionCapabilitiesSchema>

const routeRevisionSchema = decimalLongSchema(1n)
const ERROR_CODE_PATTERN = /^[A-Z][A-Z0-9_.-]{0,127}$/

function isObjectRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
}

function isNonBlankString(value: unknown): value is string {
  return typeof value === 'string' && value.trim().length > 0
}

function isOptionalNonBlankString(value: unknown): boolean {
  return value === undefined || isNonBlankString(value)
}

function hasValidExecutionMetadata(value: Record<string, unknown>): boolean {
  return (
    isNonBlankString(value.traceId) &&
    isNonBlankString(value.invocationId) &&
    isNonBlankString(value.processCode)
  )
}

function hasValidDuration(value: Record<string, unknown>): boolean {
  return (
    typeof value.durationMs === 'number' &&
    Number.isFinite(value.durationMs) &&
    value.durationMs >= 0
  )
}

function hasValidRouting(value: Record<string, unknown>): boolean {
  if (!isObjectRecord(value.routing)) {
    return false
  }
  const routing = value.routing
  return (
    isNonBlankString(routing.namespace) &&
    isOptionalNonBlankString(routing.requestedVersion) &&
    isOptionalNonBlankString(routing.requestedAlias) &&
    isOptionalNonBlankString(routing.effectiveVersion) &&
    isOptionalNonBlankString(routing.alias) &&
    (routing.routeRevision === undefined ||
      routeRevisionSchema.safeParse(routing.routeRevision).success) &&
    (routing.target === undefined || routing.target === 'STABLE' || routing.target === 'CANDIDATE')
  )
}

function hasValidReachedTrigger(value: unknown): boolean {
  return (
    value === undefined ||
    (isObjectRecord(value) &&
      isNonBlankString(value.nodeId) &&
      isOptionalNonBlankString(value.event) &&
      Object.keys(value).every((key) => key === 'nodeId' || key === 'event'))
  )
}

function hasValidExecutionOutcome(value: Record<string, unknown>): boolean {
  if (value.success === true) {
    return (
      value.errorCode === undefined &&
      value.error === undefined &&
      (value.result === undefined || isObjectRecord(value.result))
    )
  }
  return (
    value.success === false &&
    typeof value.errorCode === 'string' &&
    ERROR_CODE_PATTERN.test(value.errorCode) &&
    isNonBlankString(value.error) &&
    value.result === undefined
  )
}

function isExecutionResponse(value: unknown): value is ExecutionResponse {
  return (
    isObjectRecord(value) &&
    isNonBlankString(value.message) &&
    hasValidExecutionMetadata(value) &&
    hasValidDuration(value) &&
    hasValidRouting(value) &&
    hasValidReachedTrigger(value.reachedTrigger) &&
    hasValidExecutionOutcome(value)
  )
}

export async function getExecutionCapabilities(): Promise<ExecutionCapabilities> {
  const body = await apiClient.get('/api/execution-capabilities').catch((error: unknown) => {
    throw handleApiError(error)
  })
  return executionCapabilitiesSchema.parse(body)
}

/** Execute the supplied draft XML without publishing or published-version routing. */
export async function executePreview(
  request: Omit<PreviewExecutionRequest, 'params'> & { paramsJson?: string }
): Promise<PreviewExecutionDocument> {
  const { paramsJson, ...metadata } = request
  const json = await apiClient
    .post('/api/executions/preview', executionJsonBody(metadata, 'params', paramsJson), {
      ...executionJsonResponse,
      headers: { 'Content-Type': 'application/json' },
    })
    .catch((error: unknown) => {
      throw handleApiError(error)
    })
  let body: unknown
  try {
    body = typeof json === 'string' ? JSON.parse(json) : null
  } catch {
    body = null
  }
  if (typeof json !== 'string' || !isExecutionResponse(body)) {
    throw new Error('Execution request failed: backend returned an invalid response')
  }
  if (
    body.processCode !== request.code ||
    (request.invocationId != null && body.invocationId !== request.invocationId)
  ) {
    throw new Error('Execution response identity did not match the request')
  }
  // Parsed numeric result values are only used for shape validation, never for display or reuse.
  const document = { ...body, json }
  delete document.result
  return document
}
