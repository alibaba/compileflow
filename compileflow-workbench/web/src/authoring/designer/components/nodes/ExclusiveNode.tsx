import { Node } from '@antv/x6'

import { useNodeDisplayLabel } from '@/shared/processes/presentation/useNodeDisplayLabel'

import { NodeDiamond } from './NodeDiamond'

import './nodes.css'

export function ExclusiveNode({ node }: { node: Node }) {
  const data = node.getData()
  const label = useNodeDisplayLabel('exclusive', data.label)

  return (
    <div className="tbbpm-node tbbpm-node-exclusive">
      <NodeDiamond icon="?" label={label} />
    </div>
  )
}
