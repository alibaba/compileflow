import apiClient from '@/shared/api/client'
import { isOperateMockMode } from '@/shared/config/buildConfig'
import type {
  AsyncInvocationAttempt,
  AsyncInvocationAttemptListParams,
  AsyncInvocationAttemptListResponse,
  AsyncInvocationDeadLetterRequeueRequest,
  AsyncInvocationDeadLetterRequeueResponse,
  AsyncInvocationHealth,
  AsyncInvocationListParams,
  AsyncInvocationListResponse,
  AsyncInvocationRequest,
  AsyncInvocationResponse,
  AsyncInvocationSummary,
  ExecutionRoutingResult,
  PublishedProcessListParams,
  PublishedProcessListResponse,
  ProcessCreateRequest,
  ProcessDefinition,
  ProcessListParams,
  ProcessListResponse,
  ProcessModelType,
  ProcessUpdateRequest,
  ProcessVersion,
  ProcessVersionListParams,
  ProcessVersionListResponse,
} from '@/shared/contracts'
import { decimalLongSchema } from '@/shared/contracts/decimalLong'
import { requireProcessRevision } from '@/shared/contracts/processContract'
import { readUtf8File } from '@/shared/fileText'
import { validateXmlInput } from '@/shared/processes/xmlInputValidation'

import {
  readAsyncInvocationDocument,
  type AsyncInvocationDocument,
} from './asyncInvocationDocument'
import { executionJsonBody, executionJsonResponse, requireObjectJson } from './executionJson'
import { prepareMockAsyncInvocation } from './mockAsyncInvocationIdentity'

const mockAsyncInvocations = new Map<string, AsyncInvocationResponse>()
const mockAsyncInvocationRequests = new Map<string, { paramsJson: string; identity: string }>()
const mockAsyncInvocationAttempts = new Map<string, AsyncInvocationAttempt[]>()
let mockAsyncSeeded = false

function ensureMockAsyncSeed(): void {
  if (mockAsyncSeeded) return
  mockAsyncSeeded = true
  const createdAt = '2026-08-02T00:00:00.000Z'
  const startedAt = '2026-08-02T00:00:10.000Z'
  const deadLetterAt = '2026-08-02T00:01:00.000Z'
  const deadLetter: AsyncInvocationResponse = {
    invocationId: 'order-async-42',
    processCode: 'order-approval-bpmn',
    status: 'dead_letter',
    currentAttemptCount: 1,
    totalAttemptCount: 1,
    redriveCount: 0,
    maxAttempts: 1,
    retryDelayMs: 1000,
    createdAt,
    updatedAt: deadLetterAt,
    startedAt,
    completedAt: deadLetterAt,
    errorCode: 'LEASE_EXPIRED',
    error: 'Async invocation lease expired',
    routing: {
      namespace: 'default',
      requestedAlias: 'PROD',
      effectiveVersion: '1.2.0',
    },
  }
  mockAsyncInvocations.set(deadLetter.invocationId, deadLetter)
  mockAsyncInvocationAttempts.set(deadLetter.invocationId, [
    {
      attemptId: 'att-order-async-42-1',
      invocationId: deadLetter.invocationId,
      sequence: '1',
      redriveCount: 0,
      attemptNumber: 1,
      workerId: 'mock-worker',
      outcome: 'failed',
      disposition: 'dead_lettered',
      startedAt,
      finishedAt: deadLetterAt,
      error: deadLetter.error,
      errorCode: deadLetter.errorCode,
    },
  ])
}

export async function listProcesses(params: ProcessListParams = {}): Promise<ProcessListResponse> {
  if (isOperateMockMode()) {
    const { listMockProcesses } = await import('./mockProcessData')
    return listMockProcesses(params)
  }
  const response = await apiClient.get<ProcessListResponse>('/api/processes', { params })
  response.data.forEach((process) => requireProcessRevision(process.revision))
  return response
}

export async function getProcessByCode(
  code: string,
  signal?: AbortSignal
): Promise<ProcessDefinition> {
  if (isOperateMockMode()) {
    const { getMockProcessByCode } = await import('./mockProcessData')
    return getMockProcessByCode(code)
  }
  return requireDraftSnapshot(
    await apiClient.get<ProcessDefinition>(`/api/processes/${code}`, { signal }),
    code
  )
}

export async function createProcess(process: ProcessCreateRequest): Promise<ProcessDefinition> {
  if (isOperateMockMode()) {
    const { createMockProcess } = await import('./mockProcessData')
    return createMockProcess(process)
  }
  return requireDraftSnapshot(
    await apiClient.post<ProcessDefinition>('/api/processes', process),
    process.code
  )
}

export async function updateProcess(
  code: string,
  process: ProcessUpdateRequest
): Promise<ProcessDefinition> {
  requireProcessRevision(process.expectedRevision)
  if (isOperateMockMode()) {
    const { updateMockProcess } = await import('./mockProcessData')
    return updateMockProcess(code, process)
  }
  return requireDraftSnapshot(
    await apiClient.put<ProcessDefinition>(`/api/processes/${code}`, process),
    code
  )
}

export async function deleteProcess(code: string, expectedRevision: string): Promise<void> {
  requireProcessRevision(expectedRevision)
  if (isOperateMockMode()) {
    const { deleteMockProcess } = await import('./mockProcessData')
    deleteMockProcess(code, expectedRevision)
    return
  }
  await apiClient.delete(`/api/processes/${code}`, { params: { expectedRevision } })
}

export async function listProcessVersions(
  code: string,
  params: ProcessVersionListParams = {}
): Promise<ProcessVersionListResponse> {
  if (isOperateMockMode()) {
    const { listMockProcessVersions } = await import('./mockProcessData')
    return listMockProcessVersions(code, params)
  }
  const page = await apiClient.get<ProcessVersionListResponse>(`/api/processes/${code}/versions`, {
    params,
  })
  page.data.forEach((version) => requireProcessVersionIdentity(version, code))
  return page
}

export async function publishProcess(
  code: string,
  expectedRevision: string,
  idempotencyKey: string,
  changelog?: string
): Promise<ProcessVersion> {
  requireProcessRevision(expectedRevision)
  if (isOperateMockMode()) {
    const { publishMockProcess } = await import('./mockProcessData')
    return publishMockProcess(code, expectedRevision, idempotencyKey, changelog)
  }
  return requireProcessVersionIdentity(
    await apiClient.post<ProcessVersion>(
      `/api/processes/${code}/publish`,
      { changelog, expectedRevision },
      { headers: { 'Idempotency-Key': idempotencyKey } }
    ),
    code
  )
}

export async function submitAsyncInvocation(
  code: string,
  request: Omit<AsyncInvocationRequest, 'params' | 'invocationId'> & {
    invocationId: string
    paramsJson?: string
  }
): Promise<AsyncInvocationDocument> {
  const { paramsJson, ...metadata } = request
  if (isOperateMockMode()) {
    const originalParams = requireObjectJson(paramsJson ?? '{}')
    const prepared = prepareMockAsyncInvocation(code, metadata, originalParams)
    ensureMockAsyncSeed()
    if (mockAsyncInvocations.has(metadata.invocationId)) {
      if (mockAsyncInvocationRequests.get(metadata.invocationId)?.identity !== prepared.identity) {
        throw new Error(
          `invocationId is already bound to a different async request: ${metadata.invocationId}`
        )
      }
      return getAsyncInvocationDocument(metadata.invocationId)
    }
    const accepted = createMockAsyncInvocation(code, prepared.request)
    mockAsyncInvocationRequests.set(metadata.invocationId, {
      paramsJson: originalParams,
      identity: prepared.identity,
    })
    return readAsyncInvocationDocument(JSON.stringify(accepted), metadata.invocationId, code)
  }
  const body = executionJsonBody(metadata, 'params', paramsJson)
  const response = await apiClient.post(
    `/api/processes/${encodeURIComponent(code)}/async-invocations`,
    body,
    { ...executionJsonResponse, headers: { 'Content-Type': 'application/json' } }
  )
  return readAsyncInvocationDocument(response, metadata.invocationId, code)
}

export async function getAsyncInvocationDocument(
  invocationId: string,
  signal?: AbortSignal
): Promise<AsyncInvocationDocument> {
  let json: unknown
  if (isOperateMockMode()) {
    const invocation = await getAsyncInvocation(invocationId)
    const paramsJson = mockAsyncInvocationRequests.get(invocationId)?.paramsJson
    if (invocation.response?.success && paramsJson !== undefined) {
      const { response, ...metadata } = invocation
      const { result: _result, ...responseMetadata } = response
      const responseJson = executionJsonBody(
        responseMetadata,
        'result',
        `{"async":true,"params":${paramsJson}}`
      )
      json = `${JSON.stringify(metadata).slice(0, -1)},"response":${responseJson}}`
    } else {
      json = JSON.stringify(invocation)
    }
  } else {
    json = await apiClient.get(`/api/async-invocations/${encodeURIComponent(invocationId)}`, {
      ...executionJsonResponse,
      signal,
    })
  }
  return readAsyncInvocationDocument(json, invocationId)
}

export async function getAsyncInvocation(invocationId: string): Promise<AsyncInvocationResponse> {
  if (isOperateMockMode()) {
    ensureMockAsyncSeed()
    const invocation = mockAsyncInvocations.get(invocationId)
    if (!invocation) throw new Error(`Async invocation not found: ${invocationId}`)
    return Promise.resolve(invocation)
  }
  return requireInvocationIdentity(
    await apiClient.get<AsyncInvocationResponse>(`/api/async-invocations/${invocationId}`),
    invocationId
  )
}

export async function listAsyncInvocationAttempts(
  invocationId: string,
  params: AsyncInvocationAttemptListParams = {}
): Promise<AsyncInvocationAttemptListResponse> {
  if (isOperateMockMode()) {
    return Promise.resolve(listMockAsyncInvocationAttempts(invocationId, params))
  }
  const page = await apiClient.get<AsyncInvocationAttemptListResponse>(
    `/api/async-invocations/${invocationId}/attempts`,
    { params }
  )
  page.data.forEach((attempt) => requireInvocationIdentity(attempt, invocationId))
  return page
}

export async function listAsyncInvocations(
  params: AsyncInvocationListParams = {}
): Promise<AsyncInvocationListResponse> {
  if (isOperateMockMode()) return Promise.resolve(listMockAsyncInvocations(params))
  return apiClient.get<AsyncInvocationListResponse>('/api/async-invocations', { params })
}

export async function requeueAsyncInvocation(
  invocationId: string,
  expectedRedriveCount: number
): Promise<AsyncInvocationResponse> {
  requireExpectedRedriveCount(expectedRedriveCount)
  if (isOperateMockMode()) {
    ensureMockAsyncSeed()
    const invocation = mockAsyncInvocations.get(invocationId)
    if (!invocation) throw new Error(`Async invocation not found: ${invocationId}`)
    if (invocation.status !== 'dead_letter' || invocation.redriveCount !== expectedRedriveCount) {
      throw new Error(`Async invocation redrive conflict: ${invocationId}`)
    }
    const now = new Date().toISOString()
    const accepted: AsyncInvocationResponse = {
      ...invocation,
      status: 'queued',
      currentAttemptCount: 0,
      redriveCount: invocation.redriveCount + 1,
      error: undefined,
      errorCode: undefined,
      updatedAt: now,
      nextAttemptAt: now,
      startedAt: undefined,
      completedAt: undefined,
      traceId: undefined,
      leaseUntil: undefined,
      durationMs: undefined,
      response: undefined,
    }
    const completed: AsyncInvocationResponse = {
      ...accepted,
      status: 'succeeded',
      currentAttemptCount: 1,
      totalAttemptCount: accepted.totalAttemptCount + 1,
      nextAttemptAt: undefined,
      startedAt: now,
      completedAt: now,
      traceId: invocation.traceId ?? `trace-${invocationId}`,
      durationMs: invocation.durationMs ?? 0,
      response: {
        success: true,
        message: 'Mock async invocation requeued and completed',
        traceId: invocation.traceId ?? `trace-${invocationId}`,
        invocationId,
        processCode: invocation.processCode,
        durationMs: invocation.durationMs ?? 0,
        routing: invocation.routing ?? { namespace: 'default' },
        result: { requeued: true },
      },
    }
    appendMockSucceededAttempt(completed, now)
    mockAsyncInvocations.set(invocationId, completed)
    return Promise.resolve(accepted)
  }
  return requireInvocationIdentity(
    await apiClient.post<AsyncInvocationResponse>(
      `/api/async-invocations/${invocationId}/requeue`,
      {
        expectedRedriveCount,
      }
    ),
    invocationId
  )
}

export async function getAsyncInvocationHealth(): Promise<AsyncInvocationHealth> {
  if (isOperateMockMode()) return Promise.resolve(mockAsyncInvocationHealth())
  return apiClient.get<AsyncInvocationHealth>('/api/monitoring/async-invocations')
}

export async function requeueAsyncInvocationDeadLetters(
  request: AsyncInvocationDeadLetterRequeueRequest
): Promise<AsyncInvocationDeadLetterRequeueResponse> {
  if (
    !Array.isArray(request.invocations) ||
    request.invocations.length < 1 ||
    request.invocations.length > 500
  ) {
    throw new Error('invocations must contain between 1 and 500 targets')
  }
  const seen = new Set<string>()
  for (const target of request.invocations) {
    requireExpectedRedriveCount(target.expectedRedriveCount)
    if (!target.invocationId || seen.has(target.invocationId)) {
      throw new Error('invocation IDs must be nonempty and unique')
    }
    seen.add(target.invocationId)
  }
  if (isOperateMockMode()) return Promise.resolve(mockRequeueAsyncInvocationDeadLetters(request))
  const response = await apiClient.post<AsyncInvocationDeadLetterRequeueResponse>(
    '/api/async-invocations/requeue-dead-letters',
    request
  )
  if (
    !Array.isArray(response?.requeuedInvocationIds) ||
    !Array.isArray(response?.conflictedInvocationIds)
  ) {
    throw new Error('Invocation batch response identity mismatch')
  }
  const returned = [...response.requeuedInvocationIds, ...response.conflictedInvocationIds]
  if (
    returned.length !== seen.size ||
    new Set(returned).size !== seen.size ||
    returned.some((id) => !seen.has(id))
  ) {
    throw new Error('Invocation batch response identity mismatch')
  }
  return response
}

function requireExpectedRedriveCount(value: number): void {
  if (!Number.isInteger(value) || value < 0 || value > 2_147_483_646) {
    throw new Error('expectedRedriveCount must be an integer between 0 and 2147483646')
  }
}

export async function duplicateProcess(
  code: string,
  newCode: string,
  newName: string
): Promise<ProcessDefinition> {
  if (isOperateMockMode()) {
    const { duplicateMockProcess } = await import('./mockProcessData')
    return duplicateMockProcess(code, newCode, newName)
  }
  return requireDraftSnapshot(
    await apiClient.post<ProcessDefinition>(`/api/processes/${code}/duplicate`, {
      newCode,
      newName,
    }),
    newCode
  )
}

export async function exportProcessXml(code: string): Promise<Blob> {
  if (isOperateMockMode()) {
    const { getMockProcessByCode } = await import('./mockProcessData')
    const flow = getMockProcessByCode(code)
    const xml =
      flow.xml && !flow.xml.endsWith('...')
        ? flow.xml
        : '<?xml version="1.0" encoding="UTF-8"?><flow/>'
    return new Blob([xml], { type: 'application/xml' })
  }
  return apiClient.getBlob(`/api/processes/${code}/export`)
}

export async function importProcessXml(file: File): Promise<ProcessDefinition> {
  if (isOperateMockMode()) {
    const xml = await readUtf8File(file)
    const imported = parseImportedProcessXml(xml)
    const { createMockProcess } = await import('./mockProcessData')
    return createMockProcess({
      code: imported.code,
      name: imported.name,
      type: imported.type,
      xml,
      description: 'Imported from XML',
    })
  }
  const formData = new FormData()
  formData.append('file', file)
  return requireDraftSnapshot(
    await apiClient.post<ProcessDefinition>('/api/processes/import', formData)
  )
}

function parseImportedProcessXml(xml: string): {
  code: string
  name: string
  type: ProcessModelType
} {
  const validation = validateXmlInput(xml)
  if (!validation.success) throw new Error(validation.error.message)
  const document = new DOMParser().parseFromString(xml, 'application/xml')
  if (document.querySelector('parsererror')) {
    throw new Error('Imported file is not well-formed XML')
  }
  const root = document.documentElement
  if (root.localName === 'bpm' && root.namespaceURI === null) {
    const code = requiredXmlAttribute(root, 'code')
    return {
      code,
      name: root.getAttribute('name')?.trim() || code,
      type: 'TBBPM',
    }
  }
  const bpmnNamespace = 'http://www.omg.org/spec/BPMN/20100524/MODEL'
  if (root.localName === 'definitions' && root.namespaceURI === bpmnNamespace) {
    const processes = Array.from(root.children).filter(
      (element) => element.localName === 'process' && element.namespaceURI === bpmnNamespace
    )
    if (processes.length !== 1) {
      throw new Error('Imported BPMN must contain exactly one process')
    }
    const code = requiredXmlAttribute(processes[0], 'id')
    return {
      code,
      name: processes[0].getAttribute('name')?.trim() || code,
      type: 'BPMN',
    }
  }
  throw new Error(
    'Imported XML must be a TBBPM <bpm> document or a BPMN 2.0 <definitions> document'
  )
}

function requiredXmlAttribute(element: Element, name: string): string {
  const value = element.getAttribute(name)?.trim()
  if (!value) {
    throw new Error(`Imported ${element.localName} element requires a non-blank ${name} attribute`)
  }
  return value
}

function listMockAsyncInvocations(params: AsyncInvocationListParams): AsyncInvocationListResponse {
  ensureMockAsyncSeed()
  const page = params.page ?? 1
  const pageSize = params.pageSize ?? 20
  if (!Number.isInteger(page) || page < 1) {
    throw new Error('page must be greater than or equal to 1')
  }
  if (!Number.isInteger(pageSize) || pageSize < 1 || pageSize > 100) {
    throw new Error('pageSize must be between 1 and 100')
  }
  const filtered = Array.from(mockAsyncInvocations.values()).filter((invocation) => {
    if (params.status && invocation.status !== params.status) return false
    return !(params.processCode && invocation.processCode !== params.processCode)
  })
  const start = (page - 1) * pageSize
  return {
    data: filtered.slice(start, start + pageSize).map(toMockAsyncInvocationSummary),
    total: filtered.length,
    page,
    pageSize,
  }
}

function toMockAsyncInvocationSummary(invocation: AsyncInvocationResponse): AsyncInvocationSummary {
  const summary = { ...invocation }
  delete summary.response
  const routingError = invocation.payloadErrors?.routingJson
  summary.payloadErrors = routingError ? { routingJson: routingError } : undefined
  return summary
}

function listMockAsyncInvocationAttempts(
  invocationId: string,
  params: AsyncInvocationAttemptListParams
): AsyncInvocationAttemptListResponse {
  ensureMockAsyncSeed()
  if (!mockAsyncInvocations.has(invocationId)) {
    throw new Error(`Async invocation not found: ${invocationId}`)
  }
  const afterSequence = decimalLongSchema(0n).parse(params.afterSequence ?? '0')
  const limit = params.limit ?? 20
  if (!Number.isInteger(limit) || limit < 1 || limit > 100) {
    throw new Error('limit must be between 1 and 100')
  }
  const candidates = (mockAsyncInvocationAttempts.get(invocationId) ?? []).filter(
    (attempt) => BigInt(attempt.sequence) > BigInt(afterSequence)
  )
  const data = candidates.slice(0, limit)
  const hasMore = candidates.length > limit
  return {
    data,
    hasMore,
    nextAfterSequence: hasMore ? data[data.length - 1]?.sequence : undefined,
  }
}

function mockAsyncInvocationHealth(): AsyncInvocationHealth {
  ensureMockAsyncSeed()
  const invocations = Array.from(mockAsyncInvocations.values())
  const now = Date.now()
  const queuedInvocations = invocations.filter((invocation) => invocation.status === 'queued')
  const readyInvocations = queuedInvocations.filter(
    (invocation) => !invocation.nextAttemptAt || Date.parse(invocation.nextAttemptAt) <= now
  )
  const oldestReadyAt = readyInvocations.reduce(
    (oldest, invocation) =>
      Math.min(oldest, Date.parse(invocation.nextAttemptAt ?? invocation.createdAt)),
    now
  )
  const queuedCount = queuedInvocations.length
  const runningCount = invocations.filter((invocation) => invocation.status === 'running').length
  const succeededCount = invocations.filter(
    (invocation) => invocation.status === 'succeeded'
  ).length
  const deadLetterCount = invocations.filter(
    (invocation) => invocation.status === 'dead_letter'
  ).length
  const expiredRunningCount = 0
  return {
    status: deadLetterCount > 0 || expiredRunningCount > 0 ? 'degraded' : 'healthy',
    queuedCount,
    readyQueuedCount: readyInvocations.length,
    oldestReadyAgeMs: readyInvocations.length === 0 ? 0 : Math.max(0, now - oldestReadyAt),
    delayedQueuedCount: queuedCount - readyInvocations.length,
    runningCount,
    succeededCount,
    deadLetterCount,
    expiredRunningCount,
    localRunningCount: runningCount,
    dispatchedCount: 0,
    workerId: 'mock-worker',
    leaseDurationMs: 30000,
    concurrency: 4,
    checkedAt: new Date().toISOString(),
  }
}

function mockRequeueAsyncInvocationDeadLetters(
  request: AsyncInvocationDeadLetterRequeueRequest
): AsyncInvocationDeadLetterRequeueResponse {
  ensureMockAsyncSeed()
  const now = new Date().toISOString()
  const requeuedInvocationIds: string[] = []
  const conflictedInvocationIds: string[] = []
  for (const target of request.invocations) {
    const invocation = mockAsyncInvocations.get(target.invocationId)
    if (
      !invocation ||
      invocation.status !== 'dead_letter' ||
      invocation.redriveCount !== target.expectedRedriveCount
    ) {
      conflictedInvocationIds.push(target.invocationId)
      continue
    }
    requeuedInvocationIds.push(invocation.invocationId)
    mockAsyncInvocations.set(invocation.invocationId, {
      ...invocation,
      status: 'queued',
      currentAttemptCount: 0,
      redriveCount: invocation.redriveCount + 1,
      error: undefined,
      errorCode: undefined,
      traceId: undefined,
      leaseUntil: undefined,
      nextAttemptAt: now,
      durationMs: undefined,
      startedAt: undefined,
      completedAt: undefined,
      updatedAt: now,
      response: undefined,
    })
  }
  return { requeuedInvocationIds, conflictedInvocationIds }
}

function createMockAsyncInvocation(
  code: string,
  request: AsyncInvocationRequest
): AsyncInvocationResponse {
  const now = new Date().toISOString()
  const invocationId =
    request.invocationId || `inv-${Date.now()}-${Math.random().toString(36).slice(2, 11)}`
  const routing: ExecutionRoutingResult = {
    namespace: 'default',
    requestedVersion: request.routing.version,
    requestedAlias: request.routing.alias,
    effectiveVersion: request.routing.version,
    alias: request.routing.alias,
  }
  const maxAttempts = request.maxAttempts ?? 1
  const retryDelayMs = request.retryDelayMs ?? 1000
  const accepted: AsyncInvocationResponse = {
    invocationId,
    processCode: code,
    status: 'queued',
    currentAttemptCount: 0,
    totalAttemptCount: 0,
    redriveCount: 0,
    maxAttempts,
    retryDelayMs,
    createdAt: now,
    updatedAt: now,
    nextAttemptAt: now,
    routing,
  }
  const completed: AsyncInvocationResponse = {
    ...accepted,
    status: 'succeeded',
    currentAttemptCount: 1,
    totalAttemptCount: 1,
    nextAttemptAt: undefined,
    startedAt: now,
    completedAt: now,
    traceId: `trace-${invocationId}`,
    durationMs: 12,
    routing,
    response: {
      success: true,
      message: 'Mock async invocation completed',
      traceId: `trace-${invocationId}`,
      invocationId,
      processCode: code,
      durationMs: 12,
      routing,
      result: { async: true, params: request.params ?? {} },
    },
  }
  appendMockSucceededAttempt(completed, now)
  mockAsyncInvocations.set(invocationId, completed)
  return accepted
}

function appendMockSucceededAttempt(invocation: AsyncInvocationResponse, timestamp: string): void {
  const attempt: AsyncInvocationAttempt = {
    attemptId: `att-${invocation.invocationId}-${invocation.totalAttemptCount}`,
    invocationId: invocation.invocationId,
    sequence: String(invocation.totalAttemptCount),
    redriveCount: invocation.redriveCount,
    attemptNumber: invocation.currentAttemptCount,
    workerId: 'mock-worker',
    outcome: 'succeeded',
    disposition: 'succeeded',
    startedAt: invocation.startedAt ?? timestamp,
    finishedAt: invocation.completedAt ?? timestamp,
    traceId: invocation.traceId,
    durationMs: invocation.durationMs,
  }
  const attempts = mockAsyncInvocationAttempts.get(invocation.invocationId) ?? []
  mockAsyncInvocationAttempts.set(invocation.invocationId, [...attempts, attempt])
}

function requireDraftSnapshot(
  process: ProcessDefinition,
  expectedCode?: string
): ProcessDefinition {
  if (expectedCode !== undefined && process?.code !== expectedCode) {
    throw new Error('Process response identity mismatch')
  }
  requireProcessRevision(process.revision)
  return process
}

function requireProcessVersionIdentity(version: ProcessVersion, code: string): ProcessVersion {
  if (version?.processCode !== code) throw new Error('Process response identity mismatch')
  return version
}

function requireInvocationIdentity<T extends { invocationId: string }>(response: T, id: string): T {
  if (response?.invocationId !== id) throw new Error('Invocation response identity mismatch')
  return response
}

export async function listPublishedProcesses(
  params: PublishedProcessListParams = {}
): Promise<PublishedProcessListResponse> {
  if (isOperateMockMode()) {
    const { listMockPublishedProcesses } = await import('./mockProcessData')
    return listMockPublishedProcesses(params)
  }
  const page = await apiClient.get<PublishedProcessListResponse>('/api/published-processes', {
    params,
  })
  if (
    !Array.isArray(page.codes) ||
    page.codes.some((code) => typeof code !== 'string' || !code) ||
    typeof page.hasMore !== 'boolean' ||
    (page.nextCursor !== null && typeof page.nextCursor !== 'string') ||
    page.hasMore !== (page.nextCursor !== null)
  )
    throw new Error('Invalid published process catalog response')
  return page
}
