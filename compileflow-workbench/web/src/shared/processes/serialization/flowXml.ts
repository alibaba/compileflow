import type { UnifiedProcessDefinition } from '../types/flowDefinition'

import { generateBpmnXml, parseBpmnXml } from './bpmnXmlCodec'
import { generateTbbpmXml, parseTbbpmXml } from './tbbpmXmlCodec'

/**
 * Drafts use the same XML representation for saving, reopening, and exporting unfinished work.
 * Reopening checks representation integrity; Designer validation and Server preflight own
 * executable completeness.
 */
export function generateProcessXml(definition: UnifiedProcessDefinition): string {
  const xml =
    definition.type === 'BPMN' ? generateBpmnXml(definition) : generateTbbpmXml(definition)
  const parsed = definition.type === 'BPMN' ? parseBpmnXml(xml) : parseTbbpmXml(xml)
  if (!parsed.success || !parsed.data) {
    throw new Error(
      `Cannot serialize process "${definition.code}": ${parsed.error?.message ?? 'Invalid XML'}`
    )
  }
  return xml
}
