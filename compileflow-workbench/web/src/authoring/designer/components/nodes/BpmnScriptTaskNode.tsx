import { Node } from '@antv/x6'

import { useNodeDisplayLabel } from '@/shared/processes/presentation/useNodeDisplayLabel'

import { BpmnTaskSurface } from './BpmnTaskSurface'

interface BpmnScriptTaskNodeProps {
  node: Node
}

export function BpmnScriptTaskNode({ node }: BpmnScriptTaskNodeProps) {
  const data = node.getData()
  const name = useNodeDisplayLabel('bpmn:ScriptTask', data.name || data.label)
  const scriptFormat = typeof data.scriptFormat === 'string' ? data.scriptFormat : undefined

  return <BpmnTaskSurface kind="script" name={name} hint={scriptFormat} />
}
