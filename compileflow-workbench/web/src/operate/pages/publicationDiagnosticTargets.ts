import { isAxiosError } from 'axios'

import {
  parsePublicationDiagnosticTarget,
  type PublicationDiagnosticTarget,
} from '@/shared/navigation/publicationDiagnostic'

function failedPreflightItems(error: unknown, processCode: string): unknown[] {
  if (!isAxiosError(error) || error.response?.status !== 422) return []
  const body: unknown = error.response.data
  if (!body || typeof body !== 'object' || Reflect.get(body, 'code') !== 'PROCESS_PREFLIGHT_FAILED')
    return []
  const report: unknown = Reflect.get(body, 'preflight')
  if (
    !report ||
    typeof report !== 'object' ||
    Reflect.get(report, 'code') !== processCode ||
    Reflect.get(report, 'overallStatus') !== 'FAIL'
  )
    return []
  const items: unknown = Reflect.get(report, 'items')
  return Array.isArray(items) ? items : []
}

function targetFromItem(item: unknown, processCode: string, revision: string) {
  if (!item || typeof item !== 'object' || Reflect.get(item, 'status') !== 'FAIL') return null
  const diagnostic: unknown = Reflect.get(item, 'diagnostic')
  if (!diagnostic || typeof diagnostic !== 'object') return null
  const safeMessage: unknown = Reflect.get(diagnostic, 'safeMessage')
  if (typeof safeMessage !== 'string' || !safeMessage.trim()) return null
  return parsePublicationDiagnosticTarget({
    processCode,
    revision,
    nodeId: Reflect.get(diagnostic, 'nodeId'),
    problemCode: Reflect.get(diagnostic, 'problemCode'),
    fieldPath: Reflect.get(diagnostic, 'fieldPath'),
  })
}

/** Only an actual failed preflight for the submitted process can provide navigation locations. */
export function publicationDiagnosticTargets(
  error: unknown,
  processCode: string,
  revision: string
): PublicationDiagnosticTarget[] {
  const targets = new Map<string, PublicationDiagnosticTarget>()
  for (const item of failedPreflightItems(error, processCode)) {
    const target = targetFromItem(item, processCode, revision)
    if (target) {
      const key = JSON.stringify([target.nodeId, target.problemCode, target.fieldPath])
      targets.set(key, target)
    }
  }
  return [...targets.values()]
}
