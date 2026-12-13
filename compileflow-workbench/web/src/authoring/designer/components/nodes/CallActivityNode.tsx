import { Node } from '@antv/x6'

import { useNodeDisplayLabel } from '@/shared/processes/presentation/useNodeDisplayLabel'

import { BpmnTaskSurface } from './BpmnTaskSurface'

interface CallActivityNodeProps {
  node: Node
}

export function CallActivityNode({ node }: CallActivityNodeProps) {
  const data = node.getData()
  const name = useNodeDisplayLabel('bpmn:CallActivity', data.name || data.label)
  const calledElement = typeof data.calledElement === 'string' ? data.calledElement : undefined

  return (
    <BpmnTaskSurface
      kind="call"
      name={name}
      hint={calledElement ? `→ ${calledElement}` : undefined}
    />
  )
}
