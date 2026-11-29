import { configureStore } from '@reduxjs/toolkit'
import { beforeEach, describe, expect, it } from 'vitest'

import { DEFAULT_TBBPM_WITH_NODES_XML } from '@/shared/processes/tbbpmTemplates'

import { db } from '../../api/processDatabase'
import editorReducer, { createProcess, loadProcess } from '../editorSlice'

const SOURCE_DEFINITION = DEFAULT_TBBPM_WITH_NODES_XML

describe('createProcess', () => {
  beforeEach(async () => {
    await db.processes.clear()
  })

  it('validates and persists a supplied initial definition atomically', async () => {
    const store = configureStore({ reducer: editorReducer })

    const { flow: created } = await store
      .dispatch(
        createProcess({
          type: 'TBBPM',
          name: 'Copy',
          definition: SOURCE_DEFINITION,
        })
      )
      .unwrap()

    expect(created.name).toBe('Copy')
    const stored = await db.processes.get(created.id)
    expect(stored).toMatchObject({
      id: created.id,
      name: 'Copy',
      type: 'TBBPM',
    })
    expect(stored?.definition).toContain(`code="${created.code}"`)
    expect(stored?.definition).toContain('<scriptTask')
  })

  it('creates, persists, and reloads a genuinely blank TBBPM process by default', async () => {
    const store = configureStore({ reducer: editorReducer })

    const { flow: created } = await store
      .dispatch(createProcess({ type: 'TBBPM', name: 'Blank' }))
      .unwrap()

    expect(created.nodes).toEqual([])
    expect(created.connections).toEqual([])
    expect(created.variables ?? []).toEqual([])

    const stored = await db.processes.get(created.id)
    expect(stored?.definition).not.toMatch(/<(?:var|start|end|\w+Task)\b/)

    const reloaded = await store.dispatch(loadProcess(created.id)).unwrap()
    expect(reloaded.flow.nodes).toEqual([])
    expect(reloaded.flow.connections).toEqual([])
    expect(reloaded.flow.variables ?? []).toEqual([])
  })

  it.each(['TBBPM', 'BPMN'] as const)(
    'preserves template XML description after creating and reloading a %s draft',
    async (type) => {
      const description = 'Keep the template description'
      const definition =
        type === 'TBBPM'
          ? `<bpm code="template" name="Template" description="${description}"/>`
          : `<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
              targetNamespace="http://www.compileflow.org">
              <bpmn:process id="template" name="Template" isExecutable="true">
                <bpmn:documentation>${description}</bpmn:documentation>
              </bpmn:process>
            </bpmn:definitions>`
      const store = configureStore({ reducer: editorReducer })

      const { flow: created } = await store.dispatch(createProcess({ type, definition })).unwrap()
      expect(created.description).toBe(description)

      const reloaded = await store.dispatch(loadProcess(created.id)).unwrap()
      expect(reloaded.flow.description).toBe(description)
      expect((await db.processes.get(created.id))?.description).toBe(description)
    }
  )

  it('does not persist an invalid supplied definition', async () => {
    const store = configureStore({ reducer: editorReducer })

    await expect(
      store
        .dispatch(createProcess({ type: 'TBBPM', name: 'Invalid', definition: '<invalid />' }))
        .unwrap()
    ).rejects.toThrow()
    await expect(db.processes.count()).resolves.toBe(0)
  })
})
