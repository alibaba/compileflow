const NODE_PATHS: Record<string, string> = {
  start: 'M6 3.5v13l10-6.5Z',
  end: 'M4 4h12v12H4Z',
  autoTask: 'M6 9h8M4 16c3 2 4 0 5-4l2-6q1-5 5-3',
  waitTask: 'M7 5v10M13 5v10',
  timerTask: 'M17 11a7 7 0 1 1-14 0 7 7 0 1 1 14 0ZM8 1h4M10 11l3-3',
  scriptTask: 'm6 6-4 4 4 4m8-8 4 4-4 4M11 4 9 16',
  exclusive: 'M2 10l8-8 8 8-8 8ZM8 8l4 4m-4 0 4-4',
  parallel: 'M2 10l8-8 8 8-8 8ZM7 10h6m-3-3v6',
  inclusive: 'M2 10l8-8 8 8-8 8ZM13 10a3 3 0 1 1-6 0 3 3 0 1 1 6 0',
  bpmCall: 'M8 4H3v13h13v-5m-7-1 8-8m-6 0h6v6',
  subBpm: 'M3 3h14v14H3ZM7 10h6m-3-3v6',
  while: 'M3 10a7 7 0 1 1 2 5M3 4v6h5',
  foreach: 'M3 5h9M3 10h7M3 15h9m2-8 3 3-3 3',
  continue: 'M3 10h13m-5-5 5 5-5 5',
  break: 'M3 10h10m-5-5 5 5-5 5M17 4v12',
  note: 'M4 2h8l4 4v12H4Zm3 7h6m-6 4h4',
  'bpmn:ReceiveTask': 'M2 4h16v12H2Zm0 1 8 6 8-6',
}

const BPMN_GLYPHS: Record<string, string> = {
  'bpmn:StartEvent': 'start',
  'bpmn:EndEvent': 'end',
  'bpmn:ServiceTask': 'autoTask',
  'bpmn:ScriptTask': 'scriptTask',
  'bpmn:ExclusiveGateway': 'exclusive',
  'bpmn:ParallelGateway': 'parallel',
  'bpmn:InclusiveGateway': 'inclusive',
  'bpmn:CallActivity': 'bpmCall',
  'bpmn:SubProcess': 'subBpm',
}

export function NodeGlyph({ type }: { type: string }) {
  return (
    <svg
      width="18"
      height="18"
      viewBox="0 0 20 20"
      fill="none"
      stroke="currentColor"
      strokeWidth="1.65"
      strokeLinecap="round"
      strokeLinejoin="round"
    >
      <path d={NODE_PATHS[BPMN_GLYPHS[type] ?? type]} />
    </svg>
  )
}
