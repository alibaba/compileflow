import type {
  Deployment,
  DeploymentRoute,
  PublishedProcessListParams,
  PublishedProcessListResponse,
  ProcessCreateRequest,
  ProcessDefinition,
  ProcessListParams,
  ProcessListResponse,
  ProcessSummary,
  ProcessUpdateRequest,
  ProcessVersion,
  ProcessVersionListParams,
  ProcessVersionListResponse,
} from '@/shared/contracts'
import { createRandomUuid, createUniqueId } from '@/shared/identifiers'
import { DEFAULT_BPMN_WITH_EVENTS_XML } from '@/shared/processes/bpmnTemplates'
import { withProcessXmlIdentity } from '@/shared/processes/processXmlIdentity'
import { DEFAULT_TBBPM_WITH_NODES_XML } from '@/shared/processes/tbbpmTemplates'

import { requireMockProcessCode } from './mockAsyncInvocationIdentity'
import { mockDeployments, processSeeds, seededDefinition } from './mockProcessSeeds'

const mockProcesses = processSeeds.map((seed) => seededDefinition(seed, createRandomUuid()))

// A publication keeps the exact draft that was released, even if the draft is later deleted.
type Publication = { metadata: ProcessVersion; definition: ProcessDefinition }
const mockProcessVersions = new Map<string, Publication[]>()
for (const seed of processSeeds) {
  const versions = seed.versions.map((version) => {
    const definition = seededDefinition(seed, createRandomUuid(), version)
    const metadata = {
      processCode: seed.code,
      version,
      modelType: definition.type,
      changelog: '',
      createdAt: definition.updatedAt,
      publishedBy: seed.createdBy,
    }
    return { metadata, definition }
  })
  if (versions.length) mockProcessVersions.set(seed.code, versions)
}

function copyProcess(flow: ProcessDefinition): ProcessDefinition {
  return { ...flow, tags: [...flow.tags] }
}

export function getMockPublishedProcess(code: string, version: string): ProcessDefinition {
  const publication = mockProcessVersions
    .get(code)
    ?.find((entry) => entry.metadata.version === version)
  if (!publication) throw new Error('Published process not found: ' + code + '@' + version)
  return copyProcess(publication.definition)
}

function routeSnapshot(latest: Deployment): DeploymentRoute {
  return {
    processCode: latest.processCode,
    alias: latest.alias,
    stableVersion:
      latest.status === 'in_progress' || latest.status === 'aborted'
        ? (latest.baselineVersion ?? latest.version)
        : latest.version,
    candidateVersion: latest.status === 'in_progress' ? latest.version : undefined,
    candidateWeightBps: latest.status === 'in_progress' ? latest.canaryWeightBps : undefined,
    revision: latest.routeRevision,
    updatedBy: latest.strategy === 'canary' && latest.deployedAt ? 'mock-user' : latest.createdBy,
    updatedAt: Date.parse(latest.deployedAt ?? latest.createdAt),
  }
}

export function getMockDeploymentRoute(
  processCode: string,
  alias: string
): DeploymentRoute | undefined {
  let latest: Deployment | undefined
  for (const deployment of mockDeployments) {
    if (deployment.processCode !== processCode || deployment.alias !== alias) continue
    if (!latest || BigInt(deployment.routeRevision) > BigInt(latest.routeRevision))
      latest = deployment
  }
  return latest && routeSnapshot(latest)
}

export function listMockDeploymentRoutes(): DeploymentRoute[] {
  const latest = new Map<string, Deployment>()
  for (const deployment of mockDeployments) {
    const key = JSON.stringify([deployment.processCode, deployment.alias])
    const current = latest.get(key)
    if (!current || BigInt(deployment.routeRevision) > BigInt(current.routeRevision))
      latest.set(key, deployment)
  }
  return Array.from(latest.values(), routeSnapshot).filter((route) => route.stableVersion)
}

const mockPublicationIntents = new Map<string, { fingerprint: string; version: ProcessVersion }>()

function toProcessSummary(flow: ProcessDefinition): ProcessSummary {
  return {
    code: flow.code,
    name: flow.name,
    type: flow.type,
    createdAt: flow.createdAt,
    updatedAt: flow.updatedAt,
    revision: flow.revision,
    description: flow.description,
    tags: [...flow.tags],
    createdBy: flow.createdBy,
  }
}

export function listMockProcesses(params: ProcessListParams = {}): ProcessListResponse {
  const { page = 1, pageSize = 10, type, keyword } = params

  let filtered = mockProcesses

  if (type) {
    filtered = filtered.filter((f) => f.type === type)
  }

  if (keyword) {
    const lowerKeyword = keyword.toLowerCase()
    filtered = filtered.filter(
      (f) =>
        f.name.toLowerCase().includes(lowerKeyword) ||
        f.code.toLowerCase().includes(lowerKeyword) ||
        (f.description && f.description.toLowerCase().includes(lowerKeyword))
    )
  }

  // Sort by updatedAt descending (most recently updated first)
  filtered = [...filtered].sort(
    (a, b) => new Date(b.updatedAt).getTime() - new Date(a.updatedAt).getTime()
  )

  const start = (page - 1) * pageSize
  const end = start + pageSize

  return {
    data: filtered.slice(start, end).map(toProcessSummary),
    total: filtered.length,
    page,
    pageSize,
  }
}

export function getMockProcessByCode(code: string): ProcessDefinition {
  const flow = mockProcesses.find((f) => f.code === code)
  if (!flow) throw new Error(`Process not found: ${code}`)
  return copyProcess(flow)
}

export function createMockProcess(flow: ProcessCreateRequest): ProcessDefinition {
  requireMockProcessCode(flow.code)
  if (mockProcesses.some((candidate) => candidate.code === flow.code))
    throw new Error('Process code already exists')
  const now = new Date().toISOString()
  const newProcess: ProcessDefinition = {
    ...flow,
    xml:
      flow.xml ||
      withProcessXmlIdentity(
        flow.type === 'TBBPM' ? DEFAULT_TBBPM_WITH_NODES_XML : DEFAULT_BPMN_WITH_EVENTS_XML,
        flow.type,
        flow.code,
        flow.name
      ),
    createdBy: 'mock-user',
    createdAt: now,
    updatedAt: now,
    revision: createRandomUuid(),
    tags: [...(flow.tags ?? [])],
  }
  mockProcesses.push(newProcess)
  return copyProcess(newProcess)
}

export function updateMockProcess(code: string, updates: ProcessUpdateRequest): ProcessDefinition {
  const current = getMockProcessByCode(code)
  requireRevision(current, updates.expectedRevision)
  return applyMockProcessUpdate(code, updates)
}

function applyMockProcessUpdate(code: string, updates: ProcessUpdateRequest): ProcessDefinition {
  const idx = mockProcesses.findIndex((f) => f.code === code)
  if (idx === -1) throw new Error(`Process not found: ${code}`)
  mockProcesses[idx] = {
    ...mockProcesses[idx],
    name: updates.name,
    xml: updates.xml,
    description: updates.description,
    tags: [...updates.tags],
    revision: createRandomUuid(),
    updatedAt: new Date().toISOString(),
  }
  return copyProcess(mockProcesses[idx])
}

export function deleteMockProcess(code: string, expectedRevision: string): void {
  const idx = mockProcesses.findIndex((f) => f.code === code)
  if (idx === -1) return
  requireRevision(mockProcesses[idx], expectedRevision)
  mockProcesses.splice(idx, 1)
}

export function publishMockProcess(
  code: string,
  expectedRevision: string,
  idempotencyKey: string,
  changelog?: string
): ProcessVersion {
  requireMockProcessCode(code)
  const normalizedKey = idempotencyKey.trim()
  if (!normalizedKey || normalizedKey !== idempotencyKey || normalizedKey.length > 128) {
    throw new Error('Idempotency key must contain between 1 and 128 characters')
  }
  const intentKey = `${code}\u0000${normalizedKey}`
  const fingerprint = JSON.stringify([code, expectedRevision, changelog ?? ''])
  const existing = mockPublicationIntents.get(intentKey)
  if (existing) {
    if (existing.fingerprint !== fingerprint)
      throw new Error('Idempotency key was reused for a different publication request')
    return { ...existing.version }
  }
  const flow = getMockProcessByCode(code)
  requireRevision(flow, expectedRevision)
  const version: ProcessVersion = {
    processCode: code,
    version: `r-${createUniqueId()}`,
    modelType: flow.type,
    changelog: changelog ?? '',
    createdAt: new Date().toISOString(),
    publishedBy: 'mock-user',
  }
  mockProcessVersions.set(code, [
    { metadata: version, definition: flow },
    ...(mockProcessVersions.get(code) ?? []),
  ])
  mockPublicationIntents.set(intentKey, { fingerprint, version })
  return { ...version }
}

export function listMockProcessVersions(
  code: string,
  params: ProcessVersionListParams = {}
): ProcessVersionListResponse {
  const { cursor, limit = 100, versionPrefix } = params
  if (!Number.isInteger(limit) || limit < 1 || limit > 100) {
    throw new Error('limit must be between 1 and 100')
  }
  const normalizedPrefix = versionPrefix?.trim()
  const filtered = (mockProcessVersions.get(code) ?? []).filter(
    ({ metadata }) => !normalizedPrefix || metadata.version.startsWith(normalizedPrefix)
  )
  const cursorIndex = cursor
    ? filtered.findIndex(({ metadata }) => metadata.version === cursor)
    : -1
  if (cursor && cursorIndex < 0) throw new Error('Invalid process version cursor')
  const start = cursorIndex + 1
  const data = filtered.slice(start, start + limit).map(({ metadata }) => ({ ...metadata }))
  const hasMore = start + data.length < filtered.length
  return {
    data,
    nextCursor: hasMore ? (data[data.length - 1]?.version ?? null) : null,
    hasMore,
  }
}

export function duplicateMockProcess(
  code: string,
  newCode: string,
  newName: string
): ProcessDefinition {
  const source = getMockProcessByCode(code)
  return createMockProcess({
    code: newCode,
    name: newName,
    type: source.type,
    xml: withProcessXmlIdentity(source.xml, source.type, newCode, newName),
    description: source.description,
    tags: source.tags,
  })
}

function requireRevision(flow: ProcessDefinition, expectedRevision: string): void {
  if (flow.revision !== expectedRevision) {
    throw new Error(
      `Process revision mismatch: code=${flow.code}, expected=${expectedRevision}, current=${flow.revision}`
    )
  }
}

export function listMockPublishedProcesses(
  params: PublishedProcessListParams = {}
): PublishedProcessListResponse {
  const { cursor, limit = 100 } = params
  const codePrefix = params.codePrefix?.trim() || ''
  if (!Number.isInteger(limit) || limit < 1 || limit > 100) throw new Error('Invalid catalog limit')
  let after = ''
  if (cursor) {
    const decoded: unknown = JSON.parse(decodeURIComponent(atob(cursor)))
    if (
      !Array.isArray(decoded) ||
      decoded.length !== 2 ||
      decoded[0] !== codePrefix ||
      typeof decoded[1] !== 'string'
    )
      throw new Error('Invalid catalog cursor')
    after = decoded[1]
  }
  const codes = [...mockProcessVersions.entries()]
    .filter(([code, versions]) => versions.length && code.startsWith(codePrefix) && code > after)
    .map(([code]) => code)
    .sort()
  const page = codes.slice(0, limit)
  const hasMore = codes.length > limit
  return {
    codes: page,
    nextCursor: hasMore
      ? btoa(encodeURIComponent(JSON.stringify([codePrefix, page[page.length - 1]])))
      : null,
    hasMore,
  }
}
