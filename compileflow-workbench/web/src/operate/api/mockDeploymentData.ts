import { mockDeployments } from '@/shared/api/mockProcessSeeds'
import type { DeploymentListParams, DeploymentListResponse } from '@/shared/contracts'

export { mockDeployments }

export function listMockDeployments(params?: DeploymentListParams): DeploymentListResponse {
  const { processCode, keyword, alias, status, cursor, limit = 20 } = params ?? {}
  if (!Number.isInteger(limit) || limit < 1 || limit > 100) {
    throw new Error('limit must be between 1 and 100')
  }
  const normalizedKeyword = keyword?.trim().toLowerCase()
  if (normalizedKeyword && normalizedKeyword.length > 128) {
    throw new Error('keyword must not exceed 128 characters')
  }
  const filtered = mockDeployments
    .filter((item) => !processCode || item.processCode === processCode)
    .filter(
      (item) =>
        !normalizedKeyword ||
        item.processCode.toLowerCase().includes(normalizedKeyword) ||
        item.id.toLowerCase().includes(normalizedKeyword)
    )
    .filter((item) => !alias || item.alias === alias)
    .filter((item) => !status || item.status === status)
    .sort((left, right) => Date.parse(right.createdAt) - Date.parse(left.createdAt))
  const cursorIndex = cursor ? filtered.findIndex((item) => item.id === cursor) : -1
  if (cursor && cursorIndex < 0) throw new Error('Invalid deployment cursor')
  const start = cursorIndex + 1
  const deployments = filtered.slice(start, start + limit).map((item) => ({ ...item }))
  const hasMore = start + deployments.length < filtered.length
  return {
    deployments,
    nextCursor: hasMore ? (deployments[deployments.length - 1]?.id ?? null) : null,
    hasMore,
  }
}
