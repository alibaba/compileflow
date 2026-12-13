import { describe, expect, it } from 'vitest'

import { findBuiltInExample } from '@/shared/api/builtInExamples'
import { parseTbbpmXml } from '@/shared/processes/serialization/tbbpmXmlCodec'
import type { TbbpmNode } from '@/shared/processes/types/tbbpm'

import { compareNodeFields } from '../compareNodeFields'

const { nodes } = parseTbbpmXml(findBuiltInExample('learn.tbbpm.parallel')!.code).data!
const left = nodes.find((node) => node.id === 'left')!
const right = nodes.find((node) => node.id === 'right')!
const differences = (a: TbbpmNode, b: TbbpmNode) =>
  compareNodeFields(a, b).filter((row) => row.different)

describe('Inspector node comparison', () => {
  it('finds the two actual differences between parallel scripts without comparing identity or layout', () => {
    expect(differences(left, right)).toMatchObject([
      { field: 'action.source', left: '20', right: '22' },
      { field: 'action.mappings[0].target', left: 'leftResult', right: 'rightResult' },
    ])
  })

  it('distinguishes unconfigured values from empty text, including documentation', () => {
    const a = { ...left, documentation: undefined }
    const b = { ...left, documentation: '', id: 'b', name: 'B', position: { x: 4, y: 8 } }
    expect(differences(a, b)).toMatchObject([
      { field: 'documentation', left: undefined, right: '' },
    ])
    expect(differences(a, { ...b, documentation: undefined })).toEqual([])
  })

  it('ignores key order but keeps the order of mappings', () => {
    const action = left.properties.action!
    const a = { ...left, properties: { action: { ...action, method: 'x', bean: 'y' } } }
    const reordered = { bean: 'y', method: 'x', ...action }
    expect(differences(a, { ...a, properties: { action: reordered } })).toEqual([])
    const withMappings = (targets: string[]): TbbpmNode => ({
      ...left,
      properties: {
        action: { ...action, mappings: targets.map((target) => ({ direction: 'output', target })) },
      },
    })
    expect(differences(withMappings(['a', 'b']), withMappings(['b', 'a']))).toMatchObject([
      { field: 'action.mappings[0].target', left: 'a', right: 'b' },
      { field: 'action.mappings[1].target', left: 'b', right: 'a' },
    ])
  })
})
