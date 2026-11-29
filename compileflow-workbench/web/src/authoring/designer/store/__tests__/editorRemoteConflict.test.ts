import axios, { AxiosError, type AxiosRequestConfig } from 'axios'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

vi.mock('@/shared/config/buildConfig', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/shared/config/buildConfig')>()),
  isOperateMockMode: () => false,
}))

const originalRevision = '11111111-1111-4111-8111-111111111111'
const currentRevision = '22222222-2222-4222-8222-222222222222'

afterEach(() => vi.restoreAllMocks())

async function createRemoteDraftFixture(status: number) {
  vi.resetModules()
  const code = status === 409 ? 'PROCESS_REVISION_CONFLICT' : 'PROCESS_NOT_FOUND'
  const requests: AxiosRequestConfig[] = []
  const create = axios.create.bind(axios)
  vi.spyOn(axios, 'create').mockImplementation((defaults) =>
    create({
      ...defaults,
      adapter: async (config) => {
        requests.push(config)
        throw new AxiosError('Draft changed', 'ERR_BAD_REQUEST', config, undefined, {
          status,
          statusText: status === 409 ? 'Conflict' : 'Not Found',
          headers: {},
          config,
          data: {
            type: 'about:blank',
            title: 'Draft changed',
            detail: 'The remote draft changed while it was being edited',
            status,
            code,
            ...(status === 409 ? { currentRevision } : {}),
          },
        })
      },
    })
  )

  const { store } = await import('@/app/store')
  const { db } = await import('../../api/processDatabase')
  const { createProcess, loadOperateProcess, saveProcess, updateProcessInfo } =
    await import('../editorSlice')
  await db.processes.clear()
  await db.snapshots.clear()
  await store.dispatch(createProcess({ type: 'TBBPM', name: 'Remote draft' })).unwrap()
  const flow = store.getState().editor.present.currentProcess!
  store.dispatch(loadOperateProcess.pending('remote', flow.code))
  store.dispatch(
    loadOperateProcess.fulfilled(
      { flow, operateProcessCode: flow.code, revision: originalRevision, warnings: [] },
      'remote',
      flow.code
    )
  )
  store.dispatch(updateProcessInfo({ name: 'My pending edits' }))

  const conflict = {
    source: 'remote',
    status,
    code,
    currentRevision: status === 409 ? currentRevision : null,
    reason: status === 409 ? 'changed' : 'deleted',
  }

  return { store, saveProcess, flow, requests, conflict }
}

describe.each([409, 404])('remote draft conflicts through the HTTP client (%s)', (status) => {
  let fixture: Awaited<ReturnType<typeof createRemoteDraftFixture>>

  // Cold module initialization is setup work, not part of the conflict-handling deadline.
  beforeEach(async () => {
    fixture = await createRemoteDraftFixture(status)
  }, 30_000)

  it('retains edits and blocks repeated saves', async () => {
    const { store, saveProcess, flow, requests, conflict } = fixture
    await expect(store.dispatch(saveProcess()).unwrap()).rejects.toMatchObject({ conflict })
    expect(store.getState().editor.present).toMatchObject({
      currentProcess: { name: 'My pending edits' },
      isModified: true,
      operateBinding: { revision: originalRevision },
      conflict,
    })
    expect((await store.dispatch(saveProcess())).meta).toMatchObject({ condition: true })
    expect(requests).toHaveLength(1)
    expect(requests[0]).toMatchObject({ method: 'put', url: `/api/processes/${flow.code}` })
    expect(JSON.parse(requests[0]!.data as string)).toMatchObject({
      expectedRevision: originalRevision,
    })
  })
})
