import type { ComponentType } from 'react'

import type { BpmnNode } from '@/shared/processes/types/flowDefinition'
import type { TbbpmNode } from '@/shared/processes/types/tbbpm'

export interface BpmnNodePropertyTabProps {
  node: BpmnNode
  onUpdate: (nodeId: string, properties: Record<string, unknown>) => void
}

export interface BpmnNodePropertyTabConfig {
  key: string
  labelKey: string
  component: ComponentType<BpmnNodePropertyTabProps>
}

export interface TbbpmNodePropertyTabProps {
  node: TbbpmNode
  onUpdate: (nodeId: string, updates: Partial<TbbpmNode['properties']>) => void
}

export interface TbbpmNodePropertyTabConfig {
  key: string
  labelKey: string
  component: ComponentType<TbbpmNodePropertyTabProps>
}
