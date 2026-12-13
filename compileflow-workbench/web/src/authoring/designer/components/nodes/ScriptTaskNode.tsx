import { CodeOutlined } from '@ant-design/icons'
import { Node } from '@antv/x6'

import { TaskNodeContent } from './TaskNodeContent'

import './nodes.css'

interface ScriptTaskNodeProps {
  node: Node
}

export function ScriptTaskNode({ node }: ScriptTaskNodeProps) {
  return (
    <TaskNodeContent
      node={node}
      type="scriptTask"
      className="tbbpm-node-scripttask"
      icon={<CodeOutlined />}
    />
  )
}
