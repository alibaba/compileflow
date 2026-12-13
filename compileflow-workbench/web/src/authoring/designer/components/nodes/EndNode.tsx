import { Node } from '@antv/x6'

import { useNodeDisplayLabel } from '@/shared/processes/presentation/useNodeDisplayLabel'

import './nodes.css'

interface EndNodeProps {
  node: Node
}

export function EndNode({ node }: EndNodeProps) {
  const data = node.getData()
  const label = useNodeDisplayLabel('end', data.label)

  return (
    <div className="tbbpm-node tbbpm-node-end">
      <div className="node-icon" aria-hidden="true">
        ■
      </div>
      <div className="node-label" title={label}>
        {label}
      </div>
    </div>
  )
}
