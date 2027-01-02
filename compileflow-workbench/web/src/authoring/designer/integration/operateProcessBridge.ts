import type { ProcessDefinition, ProcessUpdateRequest } from '@/shared/contracts'
import { parseBpmnXml } from '@/shared/processes/serialization/bpmnXmlCodec'
import { parseTbbpmXml } from '@/shared/processes/serialization/tbbpmXmlCodec'
import type { ParseWarning } from '@/shared/processes/serialization/xmlTypes'
import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'

const OPERATE_FLOW_ID_PREFIX = 'operate:'

export function buildOperateProcessId(processCode: string): string {
  return `${OPERATE_FLOW_ID_PREFIX}${processCode}`
}

interface ParsedOperateXml {
  data: UnifiedProcessDefinition
  warnings?: ParseWarning[]
}

function parseOperateXml(xml: string, type: UnifiedProcessDefinition['type']): ParsedOperateXml {
  const parseResult = type === 'BPMN' ? parseBpmnXml(xml) : parseTbbpmXml(xml)
  if (!parseResult.success || !parseResult.data) {
    throw new Error(parseResult.error?.message || 'Failed to parse flow XML')
  }
  return {
    data: parseResult.data,
    warnings: parseResult.warnings,
  }
}

export function parseProcessContractTimestamp(
  value: string,
  field: 'createdAt' | 'updatedAt'
): number {
  const parsed = Date.parse(value)
  if (Number.isNaN(parsed)) {
    throw new Error(`Process ${field} is not a valid timestamp`)
  }
  return parsed
}

export function mapOperateDefinitionToUnified(def: ProcessDefinition): {
  flow: UnifiedProcessDefinition
  warnings: ParseWarning[]
} {
  const xml = def.xml?.trim()
  if (!xml) {
    throw new Error('Process XML is empty')
  }

  const parseResult = parseOperateXml(xml, def.type)
  const parsedUpdatedAt = parseProcessContractTimestamp(def.updatedAt, 'updatedAt')
  const parsedCreatedAt = parseProcessContractTimestamp(def.createdAt, 'createdAt')

  return {
    flow: {
      ...parseResult.data,
      id: buildOperateProcessId(def.code),
      code: def.code,
      name: def.name,
      // The XML is the editable document. An explicitly empty description clears it.
      description: parseResult.data.description ?? def.description,
      tags: [...def.tags],
      createdAt: parsedCreatedAt,
      updatedAt: parsedUpdatedAt,
    },
    warnings: parseResult.warnings ?? [],
  }
}

export function mapDesignerToOperateUpdate(
  flow: UnifiedProcessDefinition,
  xml: string,
  expectedRevision: string
): ProcessUpdateRequest {
  return {
    xml,
    name: flow.name,
    description: flow.description,
    tags: flow.tags ?? [],
    expectedRevision,
  }
}
