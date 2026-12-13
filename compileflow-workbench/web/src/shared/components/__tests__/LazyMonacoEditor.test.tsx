import type { EditorProps } from '@monaco-editor/react'
import { act, fireEvent, render, screen } from '@testing-library/react'
import type { ComponentType } from 'react'
import { useState } from 'react'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { getLoadedMonacoEditor, loadMonacoEditor } from '@/shared/monaco/loadMonacoEditor'

import { MonacoEditor } from '../LazyMonacoEditor'

vi.mock('@/shared/contexts/ThemeContext', () => ({ useTheme: () => ({ theme: 'dark' }) }))
vi.mock('@/shared/monaco/loadMonacoEditor', () => ({
  getLoadedMonacoEditor: vi.fn(),
  loadMonacoEditor: vi.fn(),
  preloadMonacoEditor: vi.fn(),
}))
vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))

const label = 'XML'
const EnhancedEditor: ComponentType<EditorProps> = ({ value, options }) => (
  <div data-testid="enhanced-editor" aria-label={options?.ariaLabel}>
    {value}
  </div>
)

function deferredEditor() {
  let resolve!: (editor: ComponentType<EditorProps>) => void
  let reject!: (error: Error) => void
  const promise = new Promise<ComponentType<EditorProps>>((ok, fail) => {
    resolve = ok
    reject = fail
  })
  vi.mocked(loadMonacoEditor).mockReturnValue(promise)
  return { resolve, reject }
}

function Page() {
  const [value, setValue] = useState('<start/>')
  return <MonacoEditor value={value} onChange={setValue} options={{ ariaLabel: label }} />
}

describe('progressive code editor', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    vi.mocked(getLoadedMonacoEditor).mockReturnValue(undefined)
  })

  it('makes the draft immediately editable and does not replace an active plain editor', async () => {
    const pending = deferredEditor()
    render(<Page />)
    const plain = screen.getByRole('textbox', { name: label })
    act(() => plain.focus())
    fireEvent.change(plain, { target: { value: '<edited/>' } })

    await act(async () => pending.resolve(EnhancedEditor))

    expect(plain).toHaveFocus()
    expect(plain).toHaveValue('<edited/>')
    expect(screen.queryByTestId('enhanced-editor')).not.toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: 'designer.loading.monacoSwitch' }))
    expect(screen.getByTestId('enhanced-editor')).toHaveTextContent('<edited/>')
  })

  it('keeps the latest script while loading and delegates Monaco history to the mounted editor', async () => {
    const pending = deferredEditor()
    const onMount = vi.fn()
    const onChange = vi.fn()
    const view = render(<MonacoEditor defaultValue="first" onChange={onChange} onMount={onMount} />)
    view.rerender(<MonacoEditor defaultValue="undo" onChange={onChange} onMount={onMount} />)
    const plain = screen.getByRole('textbox')
    expect(plain).toHaveValue('undo')
    const editor = vi.fn((props: EditorProps) => <EnhancedEditor {...props} />)
    await act(async () => pending.resolve(editor))
    const props = editor.mock.calls[0][0]
    expect(props.value).toBeUndefined()
    expect(props.defaultValue).toBe('undo')
    expect(props.theme).toBe('vs-dark')
    const mount = props.onMount!
    const args = [{}, {}] as Parameters<typeof mount>
    mount(...args)
    expect(onMount).toHaveBeenCalledExactlyOnceWith(...args)
    expect(onChange).not.toHaveBeenCalled()
  })

  it('automatically upgrades an untouched editor once the module is available', async () => {
    const pending = deferredEditor()
    render(<Page />)
    expect(screen.getByRole('textbox', { name: label })).toBeInTheDocument()

    await act(async () => pending.resolve(EnhancedEditor))

    expect(screen.getByTestId('enhanced-editor')).toHaveTextContent('<start/>')
    expect(screen.queryByTestId('plain-code-editor')).not.toBeInTheDocument()
  })

  it('keeps the plain editor usable when the enhanced editor fails to load', async () => {
    const pending = deferredEditor()
    render(<Page />)

    await act(async () => pending.reject(new Error('resource unavailable')))

    const plain = screen.getByRole('textbox', { name: label })
    fireEvent.change(plain, { target: { value: '<still-editable/>' } })
    expect(plain).toHaveValue('<still-editable/>')
    expect(screen.getByRole('status')).toHaveTextContent('designer.loading.monacoUnavailable')
    expect(screen.queryByRole('button')).not.toBeInTheDocument()
  })

  it('uses an already loaded editor without mounting a transient plain textarea', () => {
    vi.mocked(getLoadedMonacoEditor).mockReturnValue(EnhancedEditor)
    render(<Page />)
    expect(screen.getByTestId('enhanced-editor')).toHaveTextContent('<start/>')
    expect(screen.queryByTestId('plain-code-editor')).not.toBeInTheDocument()
    expect(loadMonacoEditor).not.toHaveBeenCalled()
  })
})
