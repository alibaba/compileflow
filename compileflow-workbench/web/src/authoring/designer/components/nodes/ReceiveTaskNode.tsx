import { Node } from '@antv/x6'

import { useNodeDisplayLabel } from '@/shared/processes/presentation/useNodeDisplayLabel'

import { BpmnTaskSurface } from './BpmnTaskSurface'

interface ReceiveTaskNodeProps {
  node: Node
}

export function ReceiveTaskNode({ node }: ReceiveTaskNodeProps) {
  const data = node.getData()
  const name = useNodeDisplayLabel('bpmn:ReceiveTask', data.name || data.label)
  const messageRef = typeof data.messageRef === 'string' ? data.messageRef : undefined

  return (
    <BpmnTaskSurface
      kind="receive"
      name={name}
      hint={messageRef ? `msg: ${messageRef}` : undefined}
    />
  )
}
