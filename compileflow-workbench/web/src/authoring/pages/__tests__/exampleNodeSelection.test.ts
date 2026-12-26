import { afterEach, describe, expect, it, vi } from 'vitest'

import * as site from '@/shared/config/siteEntry'

import { requestedExampleNode } from '../exampleNodeSelection'

const exampleId = 'learn.tbbpm.parallel'
const entry = '?modelType=tbbpm&exampleId=' + exampleId + '&source=example'
const search = entry + '&nodeId=join'

describe('example node selection', () => {
  afterEach(() => {
    vi.restoreAllMocks()
  })

  it('receives the node only for the matching public site example', () => {
    const mode = vi.spyOn(site, 'isSiteWorkbench').mockReturnValue(false)
    expect(requestedExampleNode(exampleId, { state: null, search })).toBeUndefined()
    mode.mockReturnValue(true)
    expect(requestedExampleNode(exampleId, { state: null, search })).toBe('join')
    expect(requestedExampleNode('other', { state: null, search })).toBeUndefined()
  })

  it('keeps router state authoritative, including when it refers to another example', () => {
    vi.spyOn(site, 'isSiteWorkbench').mockReturnValue(true)
    const state = { exampleId, nodeId: 'fork' }
    expect(requestedExampleNode(exampleId, { state, search })).toBe('fork')
    expect(requestedExampleNode('other', { state, search })).toBeUndefined()
  })

  it.each([
    entry,
    search + '&nodeId=left',
    search + '&exampleId=other',
    search.replace('source=example', 'source=workspaceProcess'),
    entry + '&nodeId=%00',
    entry + '&nodeId=' + 'a'.repeat(129),
  ])('ignores incomplete or ambiguous links (%s)', (query) => {
    vi.spyOn(site, 'isSiteWorkbench').mockReturnValue(true)
    expect(requestedExampleNode(exampleId, { state: null, search: query })).toBeUndefined()
  })
})
