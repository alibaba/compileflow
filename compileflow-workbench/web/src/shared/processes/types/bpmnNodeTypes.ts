export const BPMN_NODE_TYPES = [
  'bpmn:StartEvent',
  'bpmn:EndEvent',
  'bpmn:ServiceTask',
  'bpmn:ScriptTask',
  'bpmn:ReceiveTask',
  'bpmn:ExclusiveGateway',
  'bpmn:ParallelGateway',
  'bpmn:InclusiveGateway',
  'bpmn:CallActivity',
  'bpmn:SubProcess',
] as const

export type BpmnNodeType = (typeof BPMN_NODE_TYPES)[number]

export const BPMN_NODE_SIZES: Readonly<Record<BpmnNodeType, { width: number; height: number }>> = {
  'bpmn:StartEvent': { width: 36, height: 36 },
  'bpmn:EndEvent': { width: 36, height: 36 },
  'bpmn:ServiceTask': { width: 100, height: 80 },
  'bpmn:ScriptTask': { width: 100, height: 80 },
  'bpmn:ReceiveTask': { width: 100, height: 80 },
  'bpmn:ExclusiveGateway': { width: 50, height: 50 },
  'bpmn:ParallelGateway': { width: 50, height: 50 },
  'bpmn:InclusiveGateway': { width: 50, height: 50 },
  'bpmn:CallActivity': { width: 140, height: 100 },
  'bpmn:SubProcess': { width: 320, height: 220 },
}

const BPMN_NODE_TYPE_SET: ReadonlySet<string> = new Set(BPMN_NODE_TYPES)

export function isBpmnNodeType(value: string): value is BpmnNodeType {
  return BPMN_NODE_TYPE_SET.has(value)
}

export interface MultiInstanceLoopCharacteristics {
  id?: string
  type: 'multiInstance'
  isSequential: boolean
  collection: string
  item: string
  itemType?: string
  index?: string
  target?: string
  source?: string
}

export interface StandardLoopCharacteristics {
  id?: string
  type: 'standard'
  loopCondition?: string
  testBefore?: boolean
  loopMaximum?: number
}

export type LoopCharacteristics = MultiInstanceLoopCharacteristics | StandardLoopCharacteristics
