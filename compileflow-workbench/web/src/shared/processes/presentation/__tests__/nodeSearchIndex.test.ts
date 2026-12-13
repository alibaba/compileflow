import type { TFunction } from 'i18next'
import { describe, expect, it } from 'vitest'

import { paginateResults } from '@/shared/components/resultPagination'

import type { BaseNode } from '../../types/flowDefinition'
import { buildNodeSearchIndex, matchNodeSearch } from '../nodeSearchIndex'

const node = (id: string, name: string, type = 'scriptTask', parentId?: string): BaseNode => ({
  id,
  name,
  type,
  parentId,
  position: { x: 0, y: 0 },
  properties: {},
})
const translations = {
  'designer.nodeSearch.type.scriptTask': '脚本任务',
  'designer.nodeSearch.type.foreach': '遍历循环',
}
const t = ((key: string) => translations[key as keyof typeof translations] ?? key) as TFunction

describe('shared node search projection', () => {
  it('matches the visible localized name, internal type, ID and parent scope', () => {
    const nodes = [
      node('outer', 'Review scope', 'foreach'),
      node('task-a', 'Review A', 'scriptTask', 'outer'),
      node('task-b', 'Review B'),
    ]
    const index = buildNodeSearchIndex(nodes, t)
    expect(matchNodeSearch(index, '脚本任务').map((entry) => entry.node.id)).toEqual([
      'task-a',
      'task-b',
    ])
    expect(matchNodeSearch(index, 'ＳＣＲＩＰＴＴＡＳＫ').map((entry) => entry.node.id)).toEqual([
      'task-a',
      'task-b',
    ])
    expect(matchNodeSearch(index, 'review scope').map((entry) => entry.node.id)).toEqual([
      'outer',
      'task-a',
    ])
    expect(matchNodeSearch(index, 'outer').map((entry) => entry.node.id)).toEqual([
      'outer',
      'task-a',
    ])
    expect(index[1]).toMatchObject({ scope: 'Review scope', depth: 1, kind: '脚本任务' })
  })
  it('keeps every node reachable, even for orphaned or cyclic draft ancestry', () => {
    const nodes = [
      node('a', '', 'foreach', 'b'),
      node('b', '', 'foreach', 'a'),
      node('orphan', 'Orphan', 'scriptTask', 'missing'),
    ]
    const before = structuredClone(nodes)
    const index = buildNodeSearchIndex(nodes, t)
    expect(index).toHaveLength(3)
    expect(index[0].depth).toBe(1)
    expect(index[2].scope).toBe('')
    expect(nodes).toEqual(before)
  })
  it('bounds rendered results without dropping any match, even on the last page', () => {
    const index = buildNodeSearchIndex(
      Array.from({ length: 1000 }, (_, i) => node('task' + i, 'Task ' + i)),
      t
    )
    const matching = matchNodeSearch(index, 'task')
    const seen = []
    for (let page = 0; page < 17; page++) {
      const result = paginateResults(matching, page, 60)
      expect(result.items.length).toBeLessThanOrEqual(60)
      seen.push(...result.items.map((entry) => entry.node.id))
    }
    expect(seen).toEqual(index.map((entry) => entry.node.id))
    expect(paginateResults(matching, 99, 60)).toMatchObject({
      page: 16,
      pages: 17,
      start: 961,
      end: 1000,
    })
    expect(paginateResults([], 2, 60)).toMatchObject({
      page: 0,
      pages: 1,
      start: 0,
      end: 0,
      items: [],
    })
  })
})
