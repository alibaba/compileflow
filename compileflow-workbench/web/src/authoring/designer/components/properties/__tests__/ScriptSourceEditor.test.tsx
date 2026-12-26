import type { EditorProps, OnMount } from '@monaco-editor/react'
import { act, cleanup, render } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { ScriptSourceEditor } from '../ScriptSourceEditor'

const monaco = vi.hoisted(() => ({ props: undefined as EditorProps | undefined }))

vi.mock('@/shared/components/LazyMonacoEditor', () => ({
  MonacoEditor: (props: EditorProps) => {
    monaco.props = props
    return null
  },
}))

type EditorInstance = Parameters<OnMount>[0]

function editorProps() {
  if (!monaco.props) throw new Error('Script editor has not rendered')
  return monaco.props
}

function createEditor(initialValue: string) {
  let value = initialValue
  const viewState = { cursor: 14, scrollTop: 96 }
  type Change = Parameters<NonNullable<EditorProps['onChange']>>[1]
  let onChange: ((change: Change) => void) | undefined
  let version = 1
  const notifyChange = (nextValue: string, changes: unknown[] = [], nextVersion = version + 1) => {
    value = nextValue
    version = nextVersion
    onChange?.({ changes } as Change)
  }
  const model = {
    getValue: () => value,
    getAlternativeVersionId: () => version,
    onDidChangeContent: (listener: (change: Change) => void) => {
      onChange = listener
      return {
        dispose: () => {
          onChange = undefined
        },
      }
    },
  }
  const editor = {
    getModel: () => model,
    getValue: vi.fn(() => value),
    setValue: vi.fn(notifyChange),
    saveViewState: vi.fn(() => viewState),
    restoreViewState: vi.fn(),
  }
  return {
    ...editor,
    viewState,
    type: notifyChange,
    mount: (onMount = editorProps().onMount) =>
      act(() => onMount?.(editor as unknown as EditorInstance, {} as Parameters<OnMount>[1])),
  }
}

beforeEach(() => {
  monaco.props = undefined
})
afterEach(cleanup)

describe('script editor document and text history boundaries', () => {
  it('preserves mixed line endings before the enhanced editor loads and emits each edit once', () => {
    const onChange = vi.fn()
    render(
      <ScriptSourceEditor
        language="java"
        value={'A\r\nB\rC'}
        ariaLabel="Script"
        onChange={onChange}
      />
    )
    const change = editorProps().onChange!
    act(() => change('A\nB!\nC', {} as Parameters<typeof change>[1]))
    expect(onChange).toHaveBeenCalledWith('A\r\nB!\rC')
    const editor = createEditor('A\nB\nC')
    editor.mount()
    act(() => change('A\nB?\nC', {} as Parameters<typeof change>[1]))
    expect(onChange).toHaveBeenCalledTimes(1)
  })

  it('preserves independent line separators through multi-cursor edits, undo, redo and history replacement', () => {
    const onChange = vi.fn()
    const script = (value: string) => (
      <ScriptSourceEditor language="java" value={value} ariaLabel="Script" onChange={onChange} />
    )
    const original = 'A\r\nB\rC\nD'
    const view = render(script(original))
    expect(editorProps().defaultValue).toBe('A\nB\nC\nD')
    const editor = createEditor('A\nB\nC\nD')
    editor.mount()
    const changes = [
      { range: { startLineNumber: 3, endLineNumber: 4 }, text: '' },
      { range: { startLineNumber: 1, endLineNumber: 1 }, text: '\nX' },
    ]
    act(() => editor.type('A\nX\nB\nCD', changes))
    const edited = 'A\nX\r\nB\rCD'
    expect(onChange).toHaveBeenLastCalledWith(edited)
    view.rerender(script(edited))
    act(() => editor.type('A\nB\nC\nD', [], 1))
    expect(onChange).toHaveBeenLastCalledWith(original)
    act(() => editor.type('A\nX\nB\nCD', changes, 2))
    expect(onChange).toHaveBeenLastCalledWith(edited)
    view.rerender(script('A\nX\nB\nCD'))
    expect(editor.setValue).toHaveBeenCalledExactlyOnceWith('A\nX\nB\nCD')
    act(() => editor.type('A\nX\nB\nCD!'))
    expect(onChange).toHaveBeenLastCalledWith('A\nX\nB\nCD!')
  })

  it('retains the local model when typed text returns through props or is saved', () => {
    const onChange = vi.fn()
    const view = render(
      <ScriptSourceEditor language="java" value="state_A" ariaLabel="Script" onChange={onChange} />
    )
    const editor = createEditor('state_A')
    editor.mount()

    act(() => editor.type('state_B'))
    view.rerender(
      <ScriptSourceEditor language="java" value="state_B" ariaLabel="Script" onChange={onChange} />
    )
    view.rerender(
      <ScriptSourceEditor language="java" value="state_B" ariaLabel="Script" onChange={onChange} />
    )

    expect(onChange).toHaveBeenCalledExactlyOnceWith('state_B')
    expect(editor.setValue).not.toHaveBeenCalled()
    expect(editor.getValue()).toBe('state_B')
  })

  it('synchronizes document history without reporting a user edit and preserves the view', () => {
    const onChange = vi.fn()
    const view = render(
      <ScriptSourceEditor language="java" value="state_B" ariaLabel="Script" onChange={onChange} />
    )
    const editor = createEditor('state_B')
    editor.mount()

    view.rerender(
      <ScriptSourceEditor language="java" value="state_A" ariaLabel="Script" onChange={onChange} />
    )

    expect(editor.getValue()).toBe('state_A')
    expect(editor.setValue).toHaveBeenCalledExactlyOnceWith('state_A')
    expect(editor.restoreViewState).toHaveBeenCalledExactlyOnceWith(editor.viewState)
    expect(onChange).not.toHaveBeenCalled()

    act(() => editor.type('state_C'))
    expect(onChange).toHaveBeenCalledExactlyOnceWith('state_C')
  })

  it('uses the latest source when Monaco finishes loading after a history change', () => {
    const onChange = vi.fn()
    const view = render(
      <ScriptSourceEditor language="java" value="state_A" ariaLabel="Script" onChange={onChange} />
    )
    const initialMount = editorProps().onMount
    view.rerender(
      <ScriptSourceEditor language="java" value="state_B" ariaLabel="Script" onChange={onChange} />
    )
    const editor = createEditor('state_A')
    editor.mount(initialMount)

    expect(editor.getValue()).toBe('state_B')
    expect(onChange).not.toHaveBeenCalled()
  })

  it('keeps a replacement node editor separate from the previous node instance', () => {
    const onChange = vi.fn()
    const view = render(
      <ScriptSourceEditor
        key="node_A"
        language="java"
        value="state_A"
        ariaLabel="Script"
        onChange={onChange}
      />
    )
    const first = createEditor('state_A')
    first.mount()
    view.rerender(
      <ScriptSourceEditor
        key="node_B"
        language="java"
        value="state_B"
        ariaLabel="Script"
        onChange={onChange}
      />
    )
    const second = createEditor('state_B')
    second.mount()
    view.rerender(
      <ScriptSourceEditor
        key="node_B"
        language="java"
        value="state_C"
        ariaLabel="Script"
        onChange={onChange}
      />
    )

    expect(second.getValue()).toBe('state_C')
    expect(first.getValue()).toBe('state_A')
    expect(first.setValue).not.toHaveBeenCalled()
    expect(onChange).not.toHaveBeenCalled()
  })
})
