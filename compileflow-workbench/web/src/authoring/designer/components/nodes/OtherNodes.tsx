import {
  ArrowRightOutlined,
  ClockCircleOutlined,
  CloseOutlined,
  FormOutlined,
  SyncOutlined,
} from '@ant-design/icons'
import { Node } from '@antv/x6'

import { useNodeDisplayLabel } from '@/shared/processes/presentation/useNodeDisplayLabel'

import { NodeDiamond } from './NodeDiamond'
import { TaskNodeContent } from './TaskNodeContent'

import './nodes.css'

export function TimerTaskNode({ node }: { node: Node }) {
  return (
    <TaskNodeContent
      node={node}
      type="timerTask"
      className="tbbpm-node-waittask tbbpm-node-timertask"
      icon={<ClockCircleOutlined />}
    />
  )
}

export function ParallelNode({ node }: { node: Node }) {
  const data = node.getData()
  const label = useNodeDisplayLabel('parallel', data.label)
  return (
    <div className="tbbpm-node tbbpm-node-parallel">
      <NodeDiamond icon="+" label={label} />
    </div>
  )
}

export function InclusiveNode({ node }: { node: Node }) {
  const data = node.getData()
  const label = useNodeDisplayLabel('inclusive', data.label)
  return (
    <div className="tbbpm-node tbbpm-node-inclusive">
      <NodeDiamond icon="○" label={label} />
    </div>
  )
}

export function BpmCallNode({ node }: { node: Node }) {
  return <TaskNodeContent node={node} type="bpmCall" className="tbbpm-node-subbpm" icon="◇" />
}

export function SubBpmNode({ node }: { node: Node }) {
  const data = node.getData()
  const label = useNodeDisplayLabel('subBpm', data.label)
  const kindLabel = useNodeDisplayLabel('subBpm')
  return (
    <div className="tbbpm-node tbbpm-node-subbpm">
      <div className="node-header">
        <div className="node-icon">⊞</div>
        <div className="node-copy">
          <div className="node-label" title={label}>
            {label}
          </div>
          {label !== kindLabel && <div className="node-kind">{kindLabel}</div>}
        </div>
      </div>
    </div>
  )
}

export function WhileNode({ node }: { node: Node }) {
  const data = node.getData()
  const label = useNodeDisplayLabel('while', data.label)
  const kindLabel = useNodeDisplayLabel('while')
  return (
    <div className="tbbpm-node tbbpm-node-while">
      <div className="node-header">
        <div className="node-icon" aria-hidden="true">
          <SyncOutlined />
        </div>
        <div className="node-copy">
          <div className="node-label" title={label}>
            {label}
          </div>
          {label !== kindLabel && <div className="node-kind">{kindLabel}</div>}
        </div>
      </div>
    </div>
  )
}

export function ForEachNode({ node }: { node: Node }) {
  const data = node.getData()
  const label = useNodeDisplayLabel('foreach', data.label)
  const kindLabel = useNodeDisplayLabel('foreach')
  return (
    <div className="tbbpm-node tbbpm-node-foreach">
      <div className="node-header">
        <div className="node-icon" aria-hidden="true">
          ∀
        </div>
        <div className="node-copy">
          <div className="node-label" title={label}>
            {label}
          </div>
          {label !== kindLabel && <div className="node-kind">{kindLabel}</div>}
        </div>
      </div>
    </div>
  )
}

export function ContinueNode({ node }: { node: Node }) {
  const data = node.getData()
  const label = useNodeDisplayLabel('continue', data.label)
  return (
    <div className="tbbpm-node tbbpm-node-continue">
      <div className="node-icon" aria-hidden="true">
        <ArrowRightOutlined />
      </div>
      <div className="node-label">{label}</div>
    </div>
  )
}

export function BreakNode({ node }: { node: Node }) {
  const data = node.getData()
  const label = useNodeDisplayLabel('break', data.label)
  return (
    <div className="tbbpm-node tbbpm-node-break">
      <div className="node-icon" aria-hidden="true">
        <CloseOutlined />
      </div>
      <div className="node-label">{label}</div>
    </div>
  )
}

export function NoteNode({ node }: { node: Node }) {
  const data = node.getData()
  const label = useNodeDisplayLabel('note', data.label)
  return (
    <div className="tbbpm-node tbbpm-node-note">
      <div className="node-icon" aria-hidden="true">
        <FormOutlined />
      </div>
      <div className="node-label">{label}</div>
      {typeof data.comment === 'string' && data.comment && (
        <div className="node-comment">{data.comment}</div>
      )}
    </div>
  )
}
