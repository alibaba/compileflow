import { register } from '@antv/x6-react-shape'

import { createLogger } from '@/shared/logging/logger'
import {
  BPMN_NODE_SIZES,
  BPMN_NODE_TYPES,
  isBpmnNodeType,
  type BpmnNodeType,
} from '@/shared/processes/types/bpmnNodeTypes'
import { CONNECTION_PORTS } from '@/shared/processes/types/graphTypes'

import { BpmnScriptTaskNode } from './BpmnScriptTaskNode'
import { CallActivityNode } from './CallActivityNode'
import { EndEventNode } from './EndEventNode'
import { ExclusiveGatewayNode } from './ExclusiveGatewayNode'
import { InclusiveGatewayNode } from './InclusiveGatewayNode'
import { ParallelGatewayNode } from './ParallelGatewayNode'
import { ReceiveTaskNode } from './ReceiveTaskNode'
import { ServiceTaskNode } from './ServiceTaskNode'
import { StartEventNode } from './StartEventNode'
import { SubProcessNode } from './SubProcessNode'

const logger = createLogger('RegisterBpmnNodes')

const BPMN_NODE_CONFIGS = {
  // ==================== Events ====================
  'bpmn:StartEvent': {
    shape: 'bpmn-start-event',
    component: StartEventNode,
    ...BPMN_NODE_SIZES['bpmn:StartEvent'],
    ports: CONNECTION_PORTS.map((id) => ({ id, group: id })),
  },
  'bpmn:EndEvent': {
    shape: 'bpmn-end-event',
    component: EndEventNode,
    ...BPMN_NODE_SIZES['bpmn:EndEvent'],
    ports: CONNECTION_PORTS.map((id) => ({ id, group: id })),
  },

  // ==================== Tasks ====================
  'bpmn:ServiceTask': {
    shape: 'bpmn-service-task',
    component: ServiceTaskNode,
    ...BPMN_NODE_SIZES['bpmn:ServiceTask'],
    ports: CONNECTION_PORTS.map((id) => ({ id, group: id })),
  },
  'bpmn:ScriptTask': {
    shape: 'bpmn-script-task',
    component: BpmnScriptTaskNode,
    ...BPMN_NODE_SIZES['bpmn:ScriptTask'],
    ports: CONNECTION_PORTS.map((id) => ({ id, group: id })),
  },
  'bpmn:ReceiveTask': {
    shape: 'bpmn-receive-task',
    component: ReceiveTaskNode,
    ...BPMN_NODE_SIZES['bpmn:ReceiveTask'],
    ports: CONNECTION_PORTS.map((id) => ({ id, group: id })),
  },

  // ==================== Gateways ====================
  'bpmn:ExclusiveGateway': {
    shape: 'bpmn-exclusive-gateway',
    component: ExclusiveGatewayNode,
    ...BPMN_NODE_SIZES['bpmn:ExclusiveGateway'],
    ports: CONNECTION_PORTS.map((id) => ({ id, group: id })),
  },
  'bpmn:ParallelGateway': {
    shape: 'bpmn-parallel-gateway',
    component: ParallelGatewayNode,
    ...BPMN_NODE_SIZES['bpmn:ParallelGateway'],
    ports: CONNECTION_PORTS.map((id) => ({ id, group: id })),
  },
  'bpmn:InclusiveGateway': {
    shape: 'bpmn-inclusive-gateway',
    component: InclusiveGatewayNode,
    ...BPMN_NODE_SIZES['bpmn:InclusiveGateway'],
    ports: CONNECTION_PORTS.map((id) => ({ id, group: id })),
  },

  // ==================== Subprocesses ====================
  'bpmn:CallActivity': {
    shape: 'bpmn-call-activity',
    component: CallActivityNode,
    ...BPMN_NODE_SIZES['bpmn:CallActivity'],
    ports: CONNECTION_PORTS.map((id) => ({ id, group: id })),
  },
  'bpmn:SubProcess': {
    shape: 'bpmn-sub-process',
    component: SubProcessNode,
    ...BPMN_NODE_SIZES['bpmn:SubProcess'],
    ports: CONNECTION_PORTS.map((id) => ({ id, group: id })),
  },
} as const

let isRegistered = false

export function registerBpmnNodes() {
  if (isRegistered) {
    logger.debug('BPMN nodes already registered, skipping')
    return
  }

  logger.info('Registering BPMN nodes...')

  Object.entries(BPMN_NODE_CONFIGS).forEach(([, config]) => {
    register({
      shape: config.shape,
      width: config.width,
      height: config.height,
      component: config.component,
      ports: {
        groups: {
          top: {
            position: { name: 'top', args: { dy: 6 } },
            attrs: {
              circle: {
                r: 4,
                magnet: true,
                stroke: '#31d0c6',
                strokeWidth: 2,
                fill: '#fff',
              },
            },
          },
          bottom: {
            position: { name: 'bottom', args: { dy: -6 } },
            attrs: {
              circle: {
                r: 4,
                magnet: true,
                stroke: '#31d0c6',
                strokeWidth: 2,
                fill: '#fff',
              },
            },
          },
          left: {
            position: { name: 'left', args: { dx: 6 } },
            attrs: {
              circle: {
                r: 4,
                magnet: true,
                stroke: '#31d0c6',
                strokeWidth: 2,
                fill: '#fff',
              },
            },
          },
          right: {
            position: { name: 'right', args: { dx: -6 } },
            attrs: {
              circle: {
                r: 4,
                magnet: true,
                stroke: '#31d0c6',
                strokeWidth: 2,
                fill: '#fff',
              },
            },
          },
        },
        items: config.ports,
      },
    })

    logger.debug(`Registered BPMN node: ${config.shape}`)
  })

  isRegistered = true
  logger.info('All BPMN nodes registered successfully')
}

export function getBpmnNodeConfig(nodeType: string) {
  return isBpmnNodeType(nodeType) ? BPMN_NODE_CONFIGS[nodeType] : undefined
}

const SHAPE_TO_BPMN_TYPE: ReadonlyMap<string, BpmnNodeType> = new Map(
  BPMN_NODE_TYPES.map((type) => [BPMN_NODE_CONFIGS[type].shape, type])
)

export function getBpmnTypeByShape(shape: string): BpmnNodeType | undefined {
  return SHAPE_TO_BPMN_TYPE.get(shape)
}
