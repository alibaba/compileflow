/** Compact design-time facts. Never infer a runtime result from the definition. */
export interface TaskPresentation {
  effect: boolean
  detail?: string
}

function text(value: unknown): string | undefined {
  if (typeof value !== 'string' || !value.trim()) return undefined
  const normalized = value.trim().replace(/\s+/g, ' ')
  return normalized.length > 120 ? normalized.slice(0, 119) + '…' : normalized
}

function actionFields(data: Record<string, unknown>): Record<string, unknown> {
  const value = data.action
  return value && typeof value === 'object' && !Array.isArray(value)
    ? (value as Record<string, unknown>)
    : {}
}

export function taskPresentation(type: string, data: Record<string, unknown>): TaskPresentation {
  if (type === 'waitTask') return { effect: false, detail: text(data.event) }
  if (type === 'timerTask')
    return { effect: false, detail: text(data.duration) ?? text(data.wakeAt) }
  if (type === 'bpmCall') return { effect: false, detail: text(data.code) }
  if (type !== 'autoTask' && type !== 'scriptTask') return { effect: false }

  const action = actionFields(data)
  const effect = action.execution === 'effect'
  if (action.actionType === 'script') return { effect, detail: text(action.language) }
  const owner =
    action.actionType === 'bean'
      ? text(action.bean)
      : action.actionType === 'class'
        ? text(action.className)?.split('.').pop()
        : undefined
  const method = text(action.method)
  return { effect, detail: owner && method ? owner + '.' + method : (owner ?? method) }
}

export function taskPresentationChanged(
  type: string,
  current: Record<string, unknown>,
  next: Record<string, unknown>
): boolean {
  const before = taskPresentation(type, current)
  const after = taskPresentation(type, next)
  return before.effect !== after.effect || before.detail !== after.detail
}
