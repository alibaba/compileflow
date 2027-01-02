import type { MessageInstance } from 'antd/es/message/interface'
import { isAxiosError } from 'axios'
import type { TFunction } from 'i18next'

import { parseProblemDetail } from '@/shared/api/errorHandler'
import { isOperateMockMode } from '@/shared/config/buildConfig'
import { createUniqueId } from '@/shared/identifiers'

type Command =
  | ['publish', code: string, revision: string]
  | ['deploy', fields: string, routeRevision: string]
  | ['rollback', deploymentId: string, routeRevision: string]
  | ['retire', processCode: string, alias: string, routeRevision: string]

export type CommitOutcome = 'COMMITTED' | 'NOT_COMMITTED' | 'UNKNOWN'

/** A server error can follow a committed write. Unreadable replies are inconclusive. */
export function commitOutcome(error: unknown): CommitOutcome {
  if (!isAxiosError(error) || !error.response) return 'UNKNOWN'
  const { status, data } = error.response
  const outcome = parseProblemDetail(data)?.extensions.commitOutcome
  if (outcome === 'COMMITTED' || outcome === 'NOT_COMMITTED' || outcome === 'UNKNOWN')
    return outcome
  return status >= 400 && status < 500 && status !== 408 ? 'NOT_COMMITTED' : 'UNKNOWN'
}

export function notifyMutationProblem(
  error: unknown,
  message: MessageInstance,
  t: TFunction,
  failureKey: string
) {
  const outcome = commitOutcome(error)
  if (outcome === 'COMMITTED') message.warning(t('deployment.commitPending'))
  else if (outcome === 'UNKNOWN') message.warning(t('deployment.commitUnknown'))
  else message.error(t(failureKey))
}

// Scoped to this SPA lifetime. Never put request bodies or keys in browser storage.
// A route change can unmount a component before its server response arrives.
const pending = new Map<string, string>()
const previews = new Map<string, string>()
const MAX_KEYS_PER_CACHE = 128

function commandIdentity(command: Command) {
  return JSON.stringify([window.location.origin, isOperateMockMode(), ...command])
}

function remember(cache: Map<string, string>, identity: string, key: string) {
  cache.delete(identity)
  cache.set(identity, key)
  if (cache.size > MAX_KEYS_PER_CACHE) cache.delete(cache.keys().next().value!)
}

// A read-only preview can reuse a submitted key, but must never evict an unanswered write.
export function publicationPreviewIntent(code: string, revision: string) {
  const identity = commandIdentity(['publish', code, revision])
  const submitted = pending.get(identity)
  if (submitted) return { idempotencyKey: submitted }
  const idempotencyKey = previews.get(identity) ?? createUniqueId()
  remember(previews, identity, idempotencyKey)
  return { idempotencyKey }
}

export function commandIntent(command: Command) {
  const identity = commandIdentity(command)
  const key = pending.get(identity) ?? previews.get(identity) ?? createUniqueId()
  previews.delete(identity)
  remember(pending, identity, key)
  return {
    key,
    release() {
      // A late response must not retire a subsequent operation on the same revision.
      if (pending.get(identity) === key) pending.delete(identity)
    },
  }
}

export async function withCommandIntent<T>(
  command: Command,
  send: (key: string) => Promise<T>
): Promise<T> {
  const intent = commandIntent(command)
  const result = await send(intent.key)
  intent.release()
  return result
}
