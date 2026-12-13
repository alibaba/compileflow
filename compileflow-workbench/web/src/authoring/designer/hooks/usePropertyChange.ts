import { useCallback } from 'react'

import type { TbbpmNode } from '@/shared/processes/types/tbbpm'

export function usePropertyChange(
  nodeId: string,
  onUpdate: (nodeId: string, updates: Partial<TbbpmNode['properties']>) => void
) {
  const handleInputChange = useCallback(
    (field: string) => (e: React.ChangeEvent<HTMLInputElement | HTMLTextAreaElement>) => {
      onUpdate(nodeId, { [field]: e.target.value })
    },
    [nodeId, onUpdate]
  )

  return { handleInputChange }
}
