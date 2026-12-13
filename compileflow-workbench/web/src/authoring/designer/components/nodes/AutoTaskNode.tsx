import { SettingOutlined } from '@ant-design/icons'
import { Node } from '@antv/x6'

import { TaskNodeContent } from './TaskNodeContent'

import './nodes.css'

export function AutoTaskNode({ node }: { node: Node }) {
  return (
    <TaskNodeContent
      node={node}
      type="autoTask"
      className="tbbpm-node-autotask"
      icon={<SettingOutlined />}
    />
  )
}
