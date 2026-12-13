import { beforeEach, describe, expect, it } from 'vitest'

import { store, UndoActionCreators } from '@/app/store'
import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'

import {
  createProcess,
  deleteProcess,
  loadOperateProcess,
  loadProcess,
  updateProcessInfo,
} from '../editorSlice'

function process(id: string): UnifiedProcessDefinition {
  return {
    id,
    code: id,
    name: id,
    type: 'TBBPM',
    nodes: [],
    connections: [],
    createdAt: 1,
    updatedAt: 1,
  }
}

describe('editor load and undo-history concurrency', () => {
  let requestSequence = 0
  beforeEach(() => {
    const requestId = `seed-${++requestSequence}`
    store.dispatch(loadProcess.pending(requestId, 'seed'))
    store.dispatch(
      loadProcess.fulfilled(
        { revision: 'local-r1', flow: process('seed'), warnings: [] },
        requestId,
        'seed'
      )
    )
    store.dispatch(updateProcessInfo({ name: 'Seed edited' }))
    expect(store.getState().editor.past).toHaveLength(1)
  })

  it.each(['local', 'remote', 'create', 'delete'] as const)(
    'resets history atomically when accepting a %s document replacement',
    (kind) => {
      store.dispatch(UndoActionCreators.undo())
      expect(store.getState().editor.future).toHaveLength(1)
      if (kind === 'local') {
        store.dispatch(loadProcess.pending('local-load', 'replacement'))
        store.dispatch(
          loadProcess.fulfilled(
            { revision: 'local-r1', flow: process('replacement'), warnings: [] },
            'local-load',
            'replacement'
          )
        )
      } else if (kind === 'remote') {
        store.dispatch(loadOperateProcess.pending('remote-load', 'replacement'))
        store.dispatch(
          loadOperateProcess.fulfilled(
            {
              revision: 'remote-r1',
              flow: process('replacement'),
              warnings: [],
              operateProcessCode: 'replacement',
            },
            'remote-load',
            'replacement'
          )
        )
      } else if (kind === 'create') {
        const args = { type: 'TBBPM' as const }
        store.dispatch(createProcess.pending('create', args))
        store.dispatch(
          createProcess.fulfilled(
            { revision: 'local-r1', flow: process('replacement') },
            'create',
            args
          )
        )
      } else {
        store.dispatch(deleteProcess.pending('delete', 'seed'))
        store.dispatch(deleteProcess.fulfilled('seed', 'delete', 'seed'))
      }

      expect(store.getState().editor.past).toHaveLength(0)
      expect(store.getState().editor.future).toHaveLength(0)
      expect(store.getState().editor.present.currentProcess?.id).toBe(
        kind === 'delete' ? undefined : 'replacement'
      )
      if (kind !== 'delete') {
        store.dispatch(updateProcessInfo({ name: 'Replacement edited' }))
        store.dispatch(UndoActionCreators.undo())
        expect(store.getState().editor.present.currentProcess?.name).toBe('replacement')
      }
    }
  )

  it('does not let a stale load replace the active process or alter its undo history', () => {
    store.dispatch(loadProcess.pending('load-a', 'process-a'))
    store.dispatch(loadProcess.pending('load-b', 'process-b'))
    store.dispatch(
      loadProcess.fulfilled(
        { revision: 'local-r1', flow: process('process-b'), warnings: [] },
        'load-b',
        'process-b'
      )
    )
    store.dispatch(updateProcessInfo({ name: 'Process B edited' }))
    expect(store.getState().editor.past).toHaveLength(1)

    store.dispatch(
      loadProcess.fulfilled(
        { revision: 'local-r1', flow: process('process-a'), warnings: [] },
        'load-a',
        'process-a'
      )
    )

    expect(store.getState().editor.present.currentProcess?.id).toBe('process-b')
    expect(store.getState().editor.present.currentProcess?.name).toBe('Process B edited')
    expect(store.getState().editor.past).toHaveLength(1)
    store.dispatch(UndoActionCreators.undo())
    expect(store.getState().editor.present.currentProcess?.name).toBe('process-b')
  })

  it('preserves history while a replacement is pending or fails', () => {
    store.dispatch(loadProcess.pending('failed-load', 'replacement'))
    expect(store.getState().editor.past).toHaveLength(1)
    store.dispatch(loadProcess.rejected(new Error('unavailable'), 'failed-load', 'replacement'))
    expect(store.getState().editor.past).toHaveLength(1)
    store.dispatch(UndoActionCreators.undo())
    expect(store.getState().editor.present.currentProcess?.name).toBe('seed')
  })
})
