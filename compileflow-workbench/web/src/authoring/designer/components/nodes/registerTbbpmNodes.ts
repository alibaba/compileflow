import { register } from '@antv/x6-react-shape'

import { createLogger } from '@/shared/logging/logger'
import { CONNECTION_PORTS } from '@/shared/processes/types/graphTypes'
import {
  isTbbpmNodeType,
  TBBPM_NODE_SIZES,
  TBBPM_NODE_TYPES,
  type TbbpmNodeType,
} from '@/shared/processes/types/tbbpm'
import { getNodeColor } from '@/shared/styles/design-tokens'

import { AutoTaskNode } from './AutoTaskNode'
import { EndNode } from './EndNode'
import { ExclusiveNode } from './ExclusiveNode'
import {
  BreakNode,
  ContinueNode,
  InclusiveNode,
  ForEachNode,
  WhileNode,
  NoteNode,
  ParallelNode,
  SubBpmNode,
  TimerTaskNode,
  BpmCallNode,
} from './OtherNodes'
import { ScriptTaskNode } from './ScriptTaskNode'
import { StartNode } from './StartNode'
import { WaitTaskNode } from './WaitTaskNode'

const logger = createLogger('RegisterTbbpmNodes')

const TBBPM_NODE_CONFIGS = {
  start: {
    shape: 'tbbpm-start',
    component: StartNode,
    ports: CONNECTION_PORTS.map((id) => ({ id, group: id })),
  },
  end: {
    shape: 'tbbpm-end',
    component: EndNode,
    ports: CONNECTION_PORTS.map((id) => ({ id, group: id })),
  },
  autoTask: {
    shape: 'tbbpm-auto-task',
    component: AutoTaskNode,
    ports: CONNECTION_PORTS.map((id) => ({ id, group: id })),
  },
  waitTask: {
    shape: 'tbbpm-wait-task',
    component: WaitTaskNode,
    ports: CONNECTION_PORTS.map((id) => ({ id, group: id })),
  },
  timerTask: {
    shape: 'tbbpm-timer-task',
    component: TimerTaskNode,
    ports: CONNECTION_PORTS.map((id) => ({ id, group: id })),
  },
  scriptTask: {
    shape: 'tbbpm-script-task',
    component: ScriptTaskNode,
    ports: CONNECTION_PORTS.map((id) => ({ id, group: id })),
  },
  exclusive: {
    shape: 'tbbpm-exclusive',
    component: ExclusiveNode,
    ports: CONNECTION_PORTS.map((id) => ({ id, group: id })),
  },
  parallel: {
    shape: 'tbbpm-parallel',
    component: ParallelNode,
    ports: CONNECTION_PORTS.map((id) => ({ id, group: id })),
  },
  inclusive: {
    shape: 'tbbpm-inclusive',
    component: InclusiveNode,
    ports: CONNECTION_PORTS.map((id) => ({ id, group: id })),
  },
  subBpm: {
    shape: 'tbbpm-sub-bpm',
    component: SubBpmNode,
    ports: CONNECTION_PORTS.map((id) => ({ id, group: id })),
  },
  bpmCall: {
    shape: 'tbbpm-bpm-call',
    component: BpmCallNode,
    ports: CONNECTION_PORTS.map((id) => ({ id, group: id })),
  },
  while: {
    shape: 'tbbpm-while',
    component: WhileNode,
    ports: CONNECTION_PORTS.map((id) => ({ id, group: id })),
  },
  foreach: {
    shape: 'tbbpm-foreach',
    component: ForEachNode,
    ports: CONNECTION_PORTS.map((id) => ({ id, group: id })),
  },
  continue: {
    shape: 'tbbpm-continue',
    component: ContinueNode,
    ports: CONNECTION_PORTS.map((id) => ({ id, group: id })),
  },
  break: {
    shape: 'tbbpm-break',
    component: BreakNode,
    ports: CONNECTION_PORTS.map((id) => ({ id, group: id })),
  },
  note: {
    shape: 'tbbpm-note',
    component: NoteNode,
    ports: [],
  },
} as const

let isRegistered = false

export function registerTbbpmNodes() {
  if (isRegistered) {
    logger.debug('Already registered, skipping')
    return
  }

  Object.entries(TBBPM_NODE_CONFIGS).forEach(([nodeType, config]) => {
    const size = TBBPM_NODE_SIZES[nodeType as TbbpmNodeType]
    const portInset = nodeType === 'start' || nodeType === 'end' ? 0 : 6
    register({
      shape: config.shape,
      width: size.width,
      height: size.height,
      component: config.component,
      effect: ['data'],
      ports: {
        groups: {
          top: {
            position: { name: 'top', args: { dy: portInset } },
            attrs: {
              circle: {
                r: 6,
                magnet: true,
                stroke: getNodeColor(nodeType),
                strokeWidth: 2,
                fill: '#fff',
              },
            },
          },
          bottom: {
            position: { name: 'bottom', args: { dy: -portInset } },
            attrs: {
              circle: {
                r: 6,
                magnet: true,
                stroke: getNodeColor(nodeType),
                strokeWidth: 2,
                fill: '#fff',
              },
            },
          },
          left: {
            position: { name: 'left', args: { dx: portInset } },
            attrs: {
              circle: {
                r: 6,
                magnet: true,
                stroke: getNodeColor(nodeType),
                strokeWidth: 2,
                fill: '#fff',
              },
            },
          },
          right: {
            position: { name: 'right', args: { dx: -portInset } },
            attrs: {
              circle: {
                r: 6,
                magnet: true,
                stroke: getNodeColor(nodeType),
                strokeWidth: 2,
                fill: '#fff',
              },
            },
          },
        },
        items: config.ports,
      },
    })
  })

  isRegistered = true
  logger.info(`Registered ${TBBPM_NODE_TYPES.length} TBBPM node types to X6`)
}

export function getTbbpmNodeConfig(nodeType: string) {
  return isTbbpmNodeType(nodeType)
    ? { ...TBBPM_NODE_CONFIGS[nodeType], ...TBBPM_NODE_SIZES[nodeType] }
    : undefined
}

const SHAPE_TO_TBBPM_TYPE: ReadonlyMap<string, TbbpmNodeType> = new Map(
  TBBPM_NODE_TYPES.map((type) => [TBBPM_NODE_CONFIGS[type].shape, type])
)

export function getTbbpmTypeByShape(shape: string): TbbpmNodeType | undefined {
  return SHAPE_TO_TBBPM_TYPE.get(shape)
}
