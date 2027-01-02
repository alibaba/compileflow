import apiClient from '@/shared/api/client'
import { isOperateMockMode } from '@/shared/config/buildConfig'
import type {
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
  },
  simulation?: { timeout: boolean }
): Promise<AsyncInvocationDocument> {
  const { paramsJson, ...metadata } = request
  if (isOperateMockMode()) {
    const originalParams = requireObjectJson(paramsJson ?? '{}')
    const { admitMockInvocation } = await import('./mockAsyncLedger')
    const accepted = await admitMockInvocation(code, metadata, originalParams, simulation?.timeout)
    if (!accepted) return getAsyncInvocationDocument(metadata.invocationId)
    return readAsyncInvocationDocument(JSON.stringify(accepted), metadata.invocationId, code)
  }
  if (simulation) throw new Error('Simulation unavailable')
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
    const { mockAsyncInvocationRequests } = await import('./mockAsyncLedger')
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
    const { mockAsyncInvocations } = await import('./mockAsyncLedger')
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
    return listMockAsyncInvocationAttempts(invocationId, params)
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
  if (isOperateMockMode()) return listMockAsyncInvocations(params)
  return apiClient.get<AsyncInvocationListResponse>('/api/async-invocations', { params })
}

export async function requeueAsyncInvocation(
  invocationId: string,
  expectedRedriveCount: number
): Promise<AsyncInvocationResponse> {
  requireExpectedRedriveCount(expectedRedriveCount)
  if (isOperateMockMode()) {
    const { mockAsyncInvocations, redriveMockInvocation } = await import('./mockAsyncLedger')
    const invocation = mockAsyncInvocations.get(invocationId)
    if (!invocation) throw new Error(`Async invocation not found: ${invocationId}`)
    if (invocation.status !== 'dead_letter' || invocation.redriveCount !== expectedRedriveCount) {
      throw new Error(`Async invocation redrive conflict: ${invocationId}`)
    }
    return redriveMockInvocation(invocation)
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
  if (isOperateMockMode()) return mockAsyncInvocationHealth()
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
  if (isOperateMockMode()) return mockRequeueAsyncInvocationDeadLetters(request)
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

export async function importProcessXml(file: File): Promise<ProcessDefinition> {
  if (isOperateMockMode()) {
    const xml = await readUtf8File(file)
    const imported = parseImportedProcessXml(xml)
    imported.description = imported.description?.trim() || undefined
    if (imported.description && [...imported.description].length > 1024) {
      throw new Error('Process description cannot exceed 1024 characters')
    }
    const { createMockProcess } = await import('./mockProcessData')
    return createMockProcess({ ...imported, xml })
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
  description?: string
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
      description: root.getAttribute('description') ?? undefined,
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
      description: importedBpmnDescription(processes[0]),
      type: 'BPMN',
    }
  }
  throw new Error(
    'Imported XML must be a TBBPM <bpm> document or a BPMN 2.0 <definitions> document'
  )
}

function importedBpmnDescription(process: Element): string | undefined {
  const documentation = Array.from(process.children).filter(
    (child) => child.namespaceURI === process.namespaceURI && child.localName === 'documentation'
  )
  if (documentation.length > 1) {
    throw new Error('Imported BPMN process has multiple documentation elements')
  }
  if (documentation[0]?.childElementCount) {
    throw new Error('Imported BPMN process documentation must contain text only')
  }
  return documentation[0]?.textContent ?? undefined
}

function requiredXmlAttribute(element: Element, name: string): string {
  const value = element.getAttribute(name)?.trim()
  if (!value) {
    throw new Error(`Imported ${element.localName} element requires a non-blank ${name} attribute`)
  }
  return value
}

async function listMockAsyncInvocations(
  params: AsyncInvocationListParams
): Promise<AsyncInvocationListResponse> {
  const { mockAsyncInvocations } = await import('./mockAsyncLedger')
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
  filtered.sort((left, right) => Date.parse(right.updatedAt) - Date.parse(left.updatedAt))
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

async function listMockAsyncInvocationAttempts(
  invocationId: string,
  params: AsyncInvocationAttemptListParams
): Promise<AsyncInvocationAttemptListResponse> {
  const { mockAsyncInvocations, mockAsyncInvocationAttempts } = await import('./mockAsyncLedger')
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

async function mockAsyncInvocationHealth(): Promise<AsyncInvocationHealth> {
  const { mockAsyncInvocations } = await import('./mockAsyncLedger')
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

async function mockRequeueAsyncInvocationDeadLetters(
  request: AsyncInvocationDeadLetterRequeueRequest
): Promise<AsyncInvocationDeadLetterRequeueResponse> {
  const { mockAsyncInvocations, redriveMockInvocation } = await import('./mockAsyncLedger')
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
    redriveMockInvocation(invocation)
  }
  return { requeuedInvocationIds, conflictedInvocationIds }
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
