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
const MAX_PENDING = 128

export function commandIntent(command: Command) {
  const identity = JSON.stringify([window.location.origin, isOperateMockMode(), ...command])
  const key = pending.get(identity) ?? createUniqueId()
  pending.delete(identity)
  pending.set(identity, key)
  if (pending.size > MAX_PENDING) pending.delete(pending.keys().next().value!)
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
