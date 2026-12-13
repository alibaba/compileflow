import { Node } from '@antv/x6'

import { useNodeDisplayLabel } from '@/shared/processes/presentation/useNodeDisplayLabel'
import type { ActionDefinition } from '@/shared/processes/types/action'

import { BpmnTaskSurface } from './BpmnTaskSurface'

interface ServiceTaskNodeProps {
  node: Node
}

export function ServiceTaskNode({ node }: ServiceTaskNodeProps) {
  const data = node.getData()
  const name = useNodeDisplayLabel('bpmn:ServiceTask', data.name || data.label)
  const actionType = (data.action as ActionDefinition | undefined)?.actionType

  return (
    <BpmnTaskSurface
      kind="service"
      name={name}
      hint={typeof actionType === 'string' ? actionType : undefined}
    />
  )
}
