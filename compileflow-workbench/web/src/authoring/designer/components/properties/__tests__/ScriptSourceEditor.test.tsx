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
  const notifyChange = (nextValue: string) => {
    value = nextValue
    editorProps().onChange?.(nextValue, {} as Parameters<NonNullable<EditorProps['onChange']>>[1])
  }
  const editor = {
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
