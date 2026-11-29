import { renderHook, waitFor } from '@testing-library/react'
import { App } from 'antd'
import type { PropsWithChildren } from 'react'
import { Provider } from 'react-redux'
import { MemoryRouter } from 'react-router-dom'
import { expect, it, vi } from 'vitest'

import { store } from '@/app/store'
import { getProcessByCode } from '@/shared/api/processes'
import type { ProcessDefinition } from '@/shared/contracts'
import type { DesignerEntryDescriptor } from '@/shared/navigation/designerNavigation'

import { useProcessInitialization } from '../useProcessInitialization'

vi.mock('@/shared/api/processes', () => ({
  getProcessByCode: vi.fn(),
  updateProcess: vi.fn(),
}))

function entry(processCode: string): DesignerEntryDescriptor {
  return {
    source: 'operateProcessCode',
    modelType: 'tbbpm',
    processCode,
    processId: null,
    templateId: null,
    exampleId: null,
  }
}

function remote(code: string): ProcessDefinition {
  return {
    code,
    name: code,
    type: 'TBBPM',
    revision: '00000000-0000-4000-8000-000000000001',
    xml: `<bpm code="${code}" name="${code}"/>`,
    createdAt: '2026-11-09T00:00:00Z',
    updatedAt: '2026-11-09T00:00:00Z',
    createdBy: 'test',
    tags: [],
  }
}

it('never reports the previous entry as ready during the first render of a new entry', async () => {
  vi.mocked(getProcessByCode).mockImplementation(async (code) => remote(code))
  const observed: Array<{ code: string | null; status: string }> = []
  const { result, rerender } = renderHook(
    ({ entryPayload }) => {
      const state = useProcessInitialization({ entryPayload })
      observed.push({ code: entryPayload.processCode, status: state.status })
      return state
    },
    {
      initialProps: { entryPayload: entry('first') },
      wrapper: ({ children }: PropsWithChildren) => (
        <Provider store={store}>
          <MemoryRouter>
            <App>{children}</App>
          </MemoryRouter>
        </Provider>
      ),
    }
  )
  await waitFor(() => expect(result.current.status).toBe('ready'))
  observed.length = 0

  rerender({ entryPayload: entry('second') })

  await waitFor(() => expect(result.current.status).toBe('ready'))
  expect(observed[0]).toEqual({ code: 'second', status: 'loading' })
  expect(store.getState().editor.present.currentProcess?.code).toBe('second')
})
