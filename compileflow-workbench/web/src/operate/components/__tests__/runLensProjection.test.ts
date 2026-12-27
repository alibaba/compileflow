import type { DurableWork } from '@/shared/api/durable'
import { parseTbbpmXml } from '@/shared/processes/serialization/tbbpmXmlCodec'

import { projectActiveOccurrences } from '../runLensProjection'

const definition = parseTbbpmXml(
  '<bpm code="approval"><start id="start"><transition to="approval"/></start><waitTask id="approval" event="reviewed"><transition to="end"/></waitTask><end id="end"/></bpm>'
).data!
function wait(sequence: string, elementId = 'approval', frontierId = 'root'): DurableWork {
  return {
    kind: 'WAIT',
    waitOccurrence: {
      occurrenceSequence: sequence,
      elementId,
      frontierId,
      event: 'reviewed',
      createdAt: '2026-10-13T20:30:00Z',
    },
  }
}
describe('Execution Lens evidence projection', () => {
  it('distinguishes occurrences, deduplicates identical rows and never paints completed nodes', () => {
    const evidence = projectActiveOccurrences(definition, [
      wait('1'),
      wait('2'),
      wait('2'),
      wait('2', 'approval', 'other-frontier'),
    ])
    expect(evidence.occurrences).toHaveLength(3)
    expect(evidence.counts.get('approval')).toBe(3)
    expect(evidence.counts.has('start')).toBe(false)
    expect(evidence.counts.has('end')).toBe(false)
  })
  it('reports unmatched and malformed evidence rather than guessing', () => {
    const evidence = projectActiveOccurrences(definition, [
      wait('1', 'missing'),
      wait('2', 'approval', ''),
    ])
    expect(evidence.unmapped).toBe(2)
    expect(evidence.counts.size).toBe(0)
  })
  it('cannot associate unqualified identities across externally called definitions', () => {
    const withCall = {
      ...definition,
      nodes: [
        ...definition.nodes,
        {
          id: 'child',
          type: 'bpmCall' as const,
          name: 'Child',
          position: { x: 0, y: 0 },
          properties: { code: 'child' },
        },
      ],
    }
    const evidence = projectActiveOccurrences(withCall, [wait('1')])
    expect(evidence.ambiguousDefinition).toBe(true)
    expect(evidence.counts.size).toBe(0)
  })
})
