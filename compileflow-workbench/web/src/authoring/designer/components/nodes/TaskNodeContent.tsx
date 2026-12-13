import type { Node } from '@antv/x6'
import type { ReactNode } from 'react'

import { useNodeDisplayLabel } from '@/shared/processes/presentation/useNodeDisplayLabel'

import { taskPresentation } from '../../canvas/taskPresentation'

export function TaskNodeContent({
  node,
  type,
  className,
  icon,
}: {
  node: Node
  type: string
  className: string
  icon: ReactNode
}) {
  const data = (node.getData() ?? {}) as Record<string, unknown>
  const label = useNodeDisplayLabel(type, typeof data.label === 'string' ? data.label : undefined)
  const kind = useNodeDisplayLabel(type)
  const { effect, detail } = taskPresentation(type, data)
  const context = effect ? 'Effect' : kind
  const tooltip = detail ? `${context} · ${detail}` : context
  const caption = effect ? tooltip : (detail ?? kind)
  return (
    <div
      className={`tbbpm-node ${className} studio-task-node`}
      data-execution-kind={effect ? 'effect' : undefined}
    >
      <div className="node-header">
        <div className="node-icon" aria-hidden="true">
          {icon}
        </div>
        <div className="node-copy">
          <div className="node-label" title={label}>
            {label}
          </div>
          {(label !== kind || detail || effect) && (
            <div className="node-kind" title={tooltip}>
              {caption}
            </div>
          )}
        </div>
      </div>
    </div>
  )
}
