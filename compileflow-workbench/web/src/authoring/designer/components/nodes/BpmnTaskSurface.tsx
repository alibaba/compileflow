import './bpmnNodes.css'

const GLYPHS = {
  service:
    'M-2-9H2L3-6 6-7 9-3 7 0 9 3 6 7 3 6 2 9H-2L-3 6-6 7-9 3-7 0-9-3-6-7-3-6ZM3 0a3 3 0 1 1-6 0 3 3 0 1 1 6 0',
  script: 'M-7-9H3l4 4V9H-7ZM3-9v5h4M-3-1h6M-3 3h6M-3 6h3',
  receive: 'M-9-6H9V6H-9ZM-9-6 0 1 9-6',
  call: 'M-2-6h-6V8H6V2M0 0l8-8M1-8h7v7',
}

interface BpmnTaskSurfaceProps {
  kind: keyof typeof GLYPHS
  name: string
  hint?: string
}

/** Place the label inside when the imported bounds have room for both text and marker. */
export function BpmnTaskSurface({ kind, name, hint }: BpmnTaskSurfaceProps) {
  const call = kind === 'call'
  return (
    <div className={`bpmn-node bpmn-task bpmn-${call ? 'call-activity' : kind + '-task'}`}>
      <svg aria-hidden="true">
        <rect x="1%" y="1%" width="98%" height="98%" rx="10" />
        <path
          d={GLYPHS[kind]}
          fill="none"
          stroke="currentColor"
          strokeWidth="1.7"
          strokeLinejoin="round"
          strokeLinecap="round"
        />
      </svg>
      <div className="bpmn-node-label">
        <div className="bpmn-node-name" title={name}>
          {name}
        </div>
        {hint && (
          <div className="bpmn-node-hint" title={hint}>
            {hint}
          </div>
        )}
      </div>
    </div>
  )
}
