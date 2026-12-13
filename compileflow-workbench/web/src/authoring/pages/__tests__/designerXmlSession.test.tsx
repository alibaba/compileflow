import { act, fireEvent, screen } from '@testing-library/react'
import { App } from 'antd'
import { Provider } from 'react-redux'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { store } from '@/app/store'
import { loadOperateProcess } from '@/authoring/designer/store/editorSlice'
import { switchView } from '@/authoring/designer/store/uiSlice'
import { renderWithAntd } from '@/test/renderWithAntd'

import UnifiedDesigner from '../UnifiedDesigner'

const editor = vi.hoisted(() => ({ mounted: vi.fn(), disposed: vi.fn() }))
vi.mock('../../hooks/useProcessInitialization', () => ({
  useProcessInitialization: () => ({ status: 'ready' }),
}))
vi.mock('../../designer/components/BpmnDesigner', () => ({ default: () => null }))
vi.mock('../../designer/components/TbbpmDesigner', () => ({ default: () => null }))
vi.mock('../../designer/components/DesignerHeader', () => ({ default: () => null }))
vi.mock('../../designer/components/DesignerStatusBar', () => ({ default: () => null }))
vi.mock('../../designer/components/LocalSnapshotsModal', () => ({ default: () => null }))
vi.mock('../../designer/hooks/useAutoSave', () => ({
  useAutoSave: () => ({ autoSavePending: false }),
}))
vi.mock('../../designer/hooks/useClipboard', () => ({
  useClipboard: () => ({ copyNodes: vi.fn(), pasteNodes: vi.fn() }),
}))
vi.mock('../../designer/hooks/useUnsavedChangesGuard', () => ({
  useUnsavedChangesGuard: () => ({ dialog: null, navigationPending: false }),
}))
vi.mock('@/shared/components/LazyMonacoEditor', async () => {
  const { useEffect } = await import('react')
  return {
    preloadMonacoEditor: vi.fn(),
    MonacoEditor: ({ value, onChange }: { value: string; onChange: (value: string) => void }) => {
      useEffect(() => {
        editor.mounted()
        return () => editor.disposed()
      }, [])
      return (
        <textarea
          aria-label="XML editor"
          value={value}
          onChange={(event) => onChange(event.target.value)}
        />
      )
    },
  }
})

function load(request: string, name: string) {
  store.dispatch(loadOperateProcess.pending(request, 'flow'))
  store.dispatch(
    loadOperateProcess.fulfilled(
      {
        flow: { id: 'flow', code: 'flow', name, type: 'TBBPM', nodes: [], connections: [] },
        operateProcessCode: 'flow',
        revision: '00000000-0000-4000-8000-000000000001',
        warnings: [],
      },
      request,
      'flow'
    )
  )
}

function mount() {
  renderWithAntd(
    <Provider store={store}>
      <App>
        <MemoryRouter initialEntries={['/designer?source=operateProcessCode&processCode=flow']}>
          <UnifiedDesigner />
        </MemoryRouter>
      </App>
    </Provider>
  )
}

describe('XML editor document lifetime', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    load('first-lifetime', 'First document')
    store.dispatch(switchView('visual'))
  })

  it('loads on demand and preserves the same editing surface across view switches', () => {
    mount()
    expect(screen.queryByRole('textbox', { name: 'XML editor' })).not.toBeInTheDocument()
    expect(editor.mounted).not.toHaveBeenCalled()

    fireEvent.click(screen.getByTestId('designer-tab-xml'))
    const input = screen.getByRole('textbox', { name: 'XML editor' }) as HTMLTextAreaElement
    fireEvent.change(input, { target: { value: '<bpm code="flow"><!-- unsaved edit --></bpm>' } })
    input.setSelectionRange(4, 12)
    fireEvent.click(screen.getByTestId('designer-tab-visual'))
    expect(input).toBeInTheDocument()
    expect(input).not.toBeVisible()
    expect(editor.disposed).not.toHaveBeenCalled()

    fireEvent.click(screen.getByTestId('designer-tab-xml'))
    expect(screen.getByRole('textbox', { name: 'XML editor' })).toBe(input)
    expect(input).toHaveValue('<bpm code="flow"><!-- unsaved edit --></bpm>')
    expect(input.selectionStart).toBe(4)
    expect(input.selectionEnd).toBe(12)
    expect(editor.mounted).toHaveBeenCalledOnce()
  })

  it('disposes the previous editor on a new document lifetime even when the process id is unchanged', () => {
    store.dispatch(switchView('xml'))
    mount()
    const previous = screen.getByRole('textbox', { name: 'XML editor' })
    fireEvent.change(previous, { target: { value: '<!-- obsolete buffer -->' } })
    act(() => {
      load('replacement-lifetime', 'Replacement document')
      store.dispatch(switchView('xml'))
    })

    const replacement = screen.getByRole('textbox', { name: 'XML editor' }) as HTMLTextAreaElement
    expect(replacement).not.toBe(previous)
    expect(previous).not.toBeInTheDocument()
    expect(replacement.value).toContain('Replacement document')
    expect(replacement.value).not.toContain('obsolete buffer')
    expect(editor.disposed).toHaveBeenCalledOnce()
    expect(editor.mounted).toHaveBeenCalledTimes(2)
  })

  it('releases a hidden editor without loading XML for the next visual document', () => {
    mount()
    fireEvent.click(screen.getByTestId('designer-tab-xml'))
    fireEvent.click(screen.getByTestId('designer-tab-visual'))
    act(() => {
      load('next-lifetime', 'Next document')
      store.dispatch(switchView('visual'))
    })

    expect(
      screen.queryByRole('textbox', { name: 'XML editor', hidden: true })
    ).not.toBeInTheDocument()
    expect(editor.disposed).toHaveBeenCalledOnce()
    expect(editor.mounted).toHaveBeenCalledOnce()
  })
})
