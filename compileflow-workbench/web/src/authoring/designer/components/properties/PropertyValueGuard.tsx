import type { ReactNode } from 'react'

import { InvalidPropertyValue } from './InvalidPropertyValue'

export function PropertyValueGuard({
  value,
  kind,
  onClear,
  children,
}: {
  value: unknown
  kind: 'string' | 'number' | 'boolean'
  onClear: () => void
  children: ReactNode
}) {
  return value === undefined || typeof value === kind ? (
    children
  ) : (
    <InvalidPropertyValue onClear={onClear} />
  )
}
