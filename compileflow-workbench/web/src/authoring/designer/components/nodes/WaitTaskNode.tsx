import { HourglassOutlined } from '@ant-design/icons'
import { Node } from '@antv/x6'

import { TaskNodeContent } from './TaskNodeContent'

import './nodes.css'

export function WaitTaskNode({ node }: { node: Node }) {
  return (
    <TaskNodeContent
      node={node}
      type="waitTask"
      className="tbbpm-node-waittask"
      icon={<HourglassOutlined />}
    />
  )
}
