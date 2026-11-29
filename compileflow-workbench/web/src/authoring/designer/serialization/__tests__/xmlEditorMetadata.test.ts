import { beforeEach, describe, expect, it } from 'vitest'

import { store } from '@/app/store'

import { loadOperateProcess, replaceImportedProcess } from '../../store/editorSlice'

describe('XML editor metadata import', () => {
  beforeEach(() => {
    store.dispatch(loadOperateProcess.pending('document', 'flow'))
    store.dispatch(
      loadOperateProcess.fulfilled(
        {
          flow: {
            id: 'flow',
            code: 'flow',
            name: 'Flow',
            description: 'Old description',
            type: 'TBBPM',
            nodes: [],
            connections: [],
          },
          operateProcessCode: 'flow',
          revision: '00000000-0000-4000-8000-000000000001',
          warnings: [],
        },
        'document',
        'flow'
      )
    )
  })

  it.each(['New description', undefined])(
    'applies XML description %s instead of restoring old document text',
    (description) => {
      store.dispatch(
        replaceImportedProcess({
          type: 'TBBPM',
          xml: `<bpm code="flow" name="Flow"${description ? ` description="${description}"` : ''}/>`,
          documentRequestId: 'document',
        })
      )
      expect(store.getState().editor.present.currentProcess?.description).toBe(description)
    }
  )
})
