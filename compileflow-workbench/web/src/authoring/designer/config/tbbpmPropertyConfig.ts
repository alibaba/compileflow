import type { TbbpmNodeType } from '@/shared/processes/types/tbbpm'

import { AutoTaskPropertiesTab } from '../components/properties/AutoTaskPropertiesTab'
import { BpmCallPropertiesTab } from '../components/properties/BpmCallPropertiesTab'
import { BreakPropertiesTab } from '../components/properties/BreakPropertiesTab'
import { ContinuePropertiesTab } from '../components/properties/ContinuePropertiesTab'
import { LoopPropertiesTab } from '../components/properties/LoopPropertiesTab'
import { NotePropertiesTab } from '../components/properties/NotePropertiesTab'
import { ParallelPropertiesTab } from '../components/properties/ParallelPropertiesTab'
import { ScriptTaskTbbpmPropertiesTab } from '../components/properties/ScriptTaskTbbpmPropertiesTab'
import { SubBpmPropertiesTab } from '../components/properties/SubBpmPropertiesTab'
import { TbbpmRoutingPropertiesTab } from '../components/properties/TbbpmRoutingPropertiesTab'
import { TimerTaskPropertiesTab } from '../components/properties/TimerTaskPropertiesTab'
import { WaitTaskPropertiesTab } from '../components/properties/WaitTaskPropertiesTab'
import type { TbbpmNodePropertyTabConfig } from '../types/propertyTabs'

const TBBPM_NODE_PROPERTY_CONFIGS: Record<TbbpmNodeType, TbbpmNodePropertyTabConfig | null> = {
  start: null,
  end: null,
  note: {
    key: 'specific',
    labelKey: 'designer.properties.tab.note',
    component: NotePropertiesTab,
  },
  autoTask: {
    key: 'specific',
    labelKey: 'designer.properties.tab.task',
    component: AutoTaskPropertiesTab,
  },
  scriptTask: {
    key: 'specific',
    labelKey: 'designer.properties.tab.script',
    component: ScriptTaskTbbpmPropertiesTab,
  },
  exclusive: {
    key: 'specific',
    labelKey: 'designer.properties.tab.exclusive',
    component: TbbpmRoutingPropertiesTab,
  },
  parallel: {
    key: 'specific',
    labelKey: 'designer.properties.tab.parallel',
    component: ParallelPropertiesTab,
  },
  inclusive: {
    key: 'specific',
    labelKey: 'designer.properties.tab.inclusive',
    component: TbbpmRoutingPropertiesTab,
  },
  subBpm: {
    key: 'specific',
    labelKey: 'designer.properties.tab.subBpm',
    component: SubBpmPropertiesTab,
  },
  bpmCall: {
    key: 'specific',
    labelKey: 'designer.properties.tab.bpmCall',
    component: BpmCallPropertiesTab,
  },
  waitTask: {
    key: 'specific',
    labelKey: 'designer.properties.tab.wait',
    component: WaitTaskPropertiesTab,
  },
  timerTask: {
    key: 'specific',
    labelKey: 'designer.properties.tab.timer',
    component: TimerTaskPropertiesTab,
  },
  while: {
    key: 'specific',
    labelKey: 'designer.properties.tab.loop',
    component: LoopPropertiesTab,
  },
  foreach: {
    key: 'specific',
    labelKey: 'designer.properties.tab.loop',
    component: LoopPropertiesTab,
  },
  break: {
    key: 'specific',
    labelKey: 'designer.properties.tab.break',
    component: BreakPropertiesTab,
  },
  continue: {
    key: 'specific',
    labelKey: 'designer.properties.tab.continue',
    component: ContinuePropertiesTab,
  },
}

export function getTbbpmPropertyConfig(nodeType: TbbpmNodeType): TbbpmNodePropertyTabConfig | null {
  return TBBPM_NODE_PROPERTY_CONFIGS[nodeType] ?? null
}
