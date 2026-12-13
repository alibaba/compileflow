import { DEFAULT_BPMN_WITH_EVENTS_XML, DEFAULT_BPMN_XML } from '@/shared/processes/bpmnTemplates'
import {
  DEFAULT_TBBPM_WITH_NODES_XML,
  TBBPM_GREETING_TEMPLATE_ID,
  TBBPM_STARTER_XML,
} from '@/shared/processes/tbbpmTemplates'

import { processStorage } from './processStorage.indexeddb'
import type { ProcessTemplate } from './processStorageTypes'

export const BUILT_IN_TEMPLATES: readonly ProcessTemplate[] = [
  {
    id: TBBPM_GREETING_TEMPLATE_ID,
    name: 'TBBPM Greeting',
    type: 'TBBPM',
    description: 'Map process inputs to a script task and return its result',
    content: DEFAULT_TBBPM_WITH_NODES_XML,
    category: 'Getting Started',
    tags: ['TBBPM', 'QLExpress'],
  },
  {
    id: 'tpl-4',
    name: 'TBBPM Starter',
    type: 'TBBPM',
    description: 'Minimal executable TBBPM flow',
    content: TBBPM_STARTER_XML,
    category: 'Getting Started',
    tags: ['TBBPM'],
  },
  {
    id: 'tpl-1',
    name: 'BPMN Starter',
    type: 'BPMN',
    description: 'Minimal executable start-to-end flow',
    content: DEFAULT_BPMN_WITH_EVENTS_XML,
    category: 'Getting Started',
    tags: ['BPMN'],
  },
  {
    id: 'tpl-3',
    name: 'Blank BPMN',
    type: 'BPMN',
    description: 'Empty BPMN process for visual modeling',
    content: DEFAULT_BPMN_XML,
    category: 'Blank',
    tags: ['BPMN'],
  },
]

export async function loadDesignerTemplate(id: string): Promise<ProcessTemplate | null> {
  return BUILT_IN_TEMPLATES.find((template) => template.id === id) ?? processStorage.getTemplate(id)
}

export async function ensureBuiltInTemplates(): Promise<ProcessTemplate[]> {
  const storedTemplates = await processStorage.listTemplates()
  await Promise.all(BUILT_IN_TEMPLATES.map((template) => processStorage.saveTemplate(template)))
  const customTemplates = storedTemplates.filter(
    (template) => !BUILT_IN_TEMPLATES.some((builtIn) => builtIn.id === template.id)
  )
  return [...BUILT_IN_TEMPLATES, ...customTemplates]
}
