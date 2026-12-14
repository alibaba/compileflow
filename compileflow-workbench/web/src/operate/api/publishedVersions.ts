import apiClient from '@/shared/api/client'
import { isOperateMockMode } from '@/shared/config/buildConfig'
import type { ProcessModelType } from '@/shared/contracts'
import { requireProcessRevision } from '@/shared/contracts/processContract'
import type { RefinedServerSchema, ServerSchema } from '@/shared/contracts/serverSchema'

export type PublicationPreview = ServerSchema<'ProcessPublicationPreviewResponse'>

export type PublishedProcessVersionDetail = RefinedServerSchema<
  'PublishedProcessVersionDetailResponse',
  { modelType: ProcessModelType }
>

function isNonBlankString(value: unknown): value is string {
  return typeof value === 'string' && value.trim().length > 0
}

function hasUniqueCallBindings(value: unknown): boolean {
  if (!Array.isArray(value)) return false
  const sites = new Set<string>()
  for (const item of value as unknown[]) {
    if (!item || typeof item !== 'object') return false
    const binding = item as Record<string, unknown>
    const { callSiteId, namespace, processCode, version } = binding
    if (!isNonBlankString(callSiteId) || sites.has(callSiteId)) return false
    if (![namespace, processCode, version].every(isNonBlankString)) return false
    sites.add(callSiteId)
  }
  return true
}

function hasPublicationMetadata(detail: PublishedProcessVersionDetail): boolean {
  return (
    // Java Instant supports dates beyond the browser's Date range.
    isNonBlankString(detail.createdAt) &&
    isNonBlankString(detail.publishedBy) &&
    (detail.sourceRevision == null || typeof detail.sourceRevision === 'string') &&
    (detail.changelog == null || typeof detail.changelog === 'string')
  )
}

function hasArtifactIdentity(detail: PublishedProcessVersionDetail | PublicationPreview): boolean {
  return (
    typeof detail.artifactDigest === 'string' &&
    /^[a-f0-9]{64}$/.test(detail.artifactDigest) &&
    hasUniqueCallBindings(detail.callBindings)
  )
}

/** Check the selected draft using the key reserved for an explicit publication. */
export async function previewPublication(
  processCode: string,
  expectedRevision: string,
  idempotencyKey: string,
  signal: AbortSignal
): Promise<PublicationPreview> {
  if (isOperateMockMode()) throw new Error('Publication checks are unavailable in demo mode')
  requireProcessRevision(expectedRevision)
  const preview = await apiClient.post<PublicationPreview>(
    `/api/processes/${encodeURIComponent(processCode)}/publication-preview`,
    { expectedRevision },
    { headers: { 'Idempotency-Key': idempotencyKey }, signal }
  )
  if (
    !preview ||
    preview.processCode !== processCode ||
    preview.revision !== expectedRevision ||
    !isNonBlankString(preview.version) ||
    typeof preview.alreadyPublished !== 'boolean' ||
    !hasArtifactIdentity(preview)
  ) {
    throw new Error('Publication preview response identity or content mismatch')
  }
  return preview
}

/** Read the immutable published artifact. Draft export is not a substitute. */
export async function getPublishedProcessVersion(
  processCode: string,
  version: string
): Promise<PublishedProcessVersionDetail> {
  if (isOperateMockMode()) throw new Error('Published artifact source is unavailable in demo mode')
  const detail = await apiClient.get<PublishedProcessVersionDetail>(
    `/api/published-processes/${encodeURIComponent(processCode)}/versions/${encodeURIComponent(version)}`
  )
  if (
    !detail ||
    detail.processCode !== processCode ||
    detail.version !== version ||
    (detail.modelType !== 'TBBPM' && detail.modelType !== 'BPMN') ||
    !isNonBlankString(detail.xmlContent) ||
    !hasPublicationMetadata(detail) ||
    !hasArtifactIdentity(detail)
  ) {
    throw new Error('Published version response identity or content mismatch')
  }
  return detail
}
