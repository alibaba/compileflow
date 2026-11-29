import { describe, expect, it } from 'vitest'

import { generateProcessXml } from '../flowXml'
import { parseTbbpmXml } from '../tbbpmXmlCodec'

function parse(xml: string) {
  const result = parseTbbpmXml(xml)
  expect(result.success).toBe(true)
  if (!result.data) throw new Error('Expected a representable TBBPM document')
  return result.data
}

describe('generated TBBPM connection identities', () => {
  it.each([
    {
      name: 'ambiguous source and target names',
      xml: `<bpm code="demo">
        <start id="a"><transition to="b_to_c"/></start>
        <end id="b_to_c"/>
        <autoTask id="a_to_b"><transition to="c"/></autoTask>
        <end id="c"/>
      </bpm>`,
      endpoints: [
        ['a', 'b_to_c'],
        ['a_to_b', 'c'],
      ],
    },
    {
      name: 'authored node names including occupied generated IDs',
      xml: `<bpm code="demo">
        <start id="start"><transition to="end"/></start>
        <end id="end"/>
        <note id="transition_start_to_end_0"/>
        <note id="transition_0"/>
        <note id="transition_1"/>
        <note id="transition_2"/>
      </bpm>`,
      endpoints: [['start', 'end']],
    },
  ])('keeps graph cells distinct with $name', ({ xml, endpoints }) => {
    const process = parse(xml)
    const ids = [...process.nodes, ...process.connections].map((cell) => cell.id)
    expect(new Set(ids).size).toBe(ids.length)
    expect(process.connections.map((edge) => [edge.sourceId, edge.targetId])).toEqual(endpoints)
    expect(parse(xml).connections).toEqual(process.connections)
    const reopened = parse(generateProcessXml(process))
    expect(reopened.nodes.map((node) => node.id)).toEqual(process.nodes.map((node) => node.id))
    expect(reopened.connections).toEqual(process.connections)
  })
})
