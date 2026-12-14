import { describe, expect, it } from 'vitest'

import {
  diagnosticNodeId,
  parsePublicationDiagnosticTarget,
} from '@/shared/navigation/publicationDiagnostic'

describe('publication diagnostic locations', () => {
  const target = {
    processCode: 'order',
    revision: '3d3a53a7-e894-4de7-8496-e9c35f2dd58c',
    nodeId: '复核' + '🚚'.repeat(510),
    problemCode: 'CF_VALIDATION_002',
    fieldPath: 'input.source',
  }

  it('retains the exact Unicode node without relaxing revision or field syntax', () => {
    expect(parsePublicationDiagnosticTarget(target)).toEqual(target)
    expect(diagnosticNodeId('$root')).toBe('$root')
    expect(parsePublicationDiagnosticTarget({ ...target, revision: 'head' })).toBeNull()
    expect(parsePublicationDiagnosticTarget({ ...target, fieldPath: 'foo()' })).not.toHaveProperty(
      'fieldPath'
    )
  })

  it.each(['🚚'.repeat(513), 'a\nb', ' a ', 'foo()', '<input>', 'id\u202e'])(
    'drops oversized or non-displayable node IDs (case %#)',
    (nodeId) => expect(parsePublicationDiagnosticTarget({ ...target, nodeId })).toBeNull()
  )
})
