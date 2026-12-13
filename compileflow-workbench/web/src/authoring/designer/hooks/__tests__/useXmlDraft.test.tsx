import { act, fireEvent, render, renderHook, screen } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'

import { XmlCodeEditorPanel } from '../../components/XmlCodeEditorPanel'
import { useXmlDraft } from '../useXmlDraft'

vi.mock('@/shared/components/LazyMonacoEditor', () => ({
  preloadMonacoEditor: vi.fn(),
  MonacoEditor: ({ value, onChange }: { value: string; onChange: (value: string) => void }) => (
    <textarea aria-label="XML" value={value} onChange={(event) => onChange(event.target.value)} />
  ),
}))

describe('page-owned XML draft', () => {
  it('retains unapplied input across panel unmount and canvas updates', () => {
    function Page({ visible, source }: { visible: boolean; source: string }) {
      const editor = useXmlDraft({
        sourceXml: source,
        documentId: 'document',
        onApply: () => {},
      })
      return visible ? <XmlCodeEditorPanel editor={editor} /> : null
    }
    const view = render(<Page visible source="original" />)
    fireEvent.change(screen.getByLabelText('XML'), { target: { value: 'unsaved' } })
    view.rerender(<Page visible={false} source="canvas edit" />)
    view.rerender(<Page visible source="canvas edit" />)
    expect(screen.getByLabelText('XML')).toHaveValue('unsaved')
  })

  it.each(['edit', 'reload', 'unchanged'] as const)(
    'save waits for XML and refuses leaving after %s',
    async (change) => {
      const order: string[] = []
      let finish!: (value: boolean) => void
      let isCurrentDraft!: () => boolean
      const persist = vi.fn((check: () => boolean) => {
        isCurrentDraft = check
        order.push('save')
        return new Promise<boolean>((resolve) => {
          finish = resolve
        })
      })
      const { result, rerender } = renderHook(
        ({ documentId }) =>
          useXmlDraft({
            sourceXml: 'original',
            documentId,
            onApply: (xml) => {
              order.push(xml)
            },
          }),
        { initialProps: { documentId: 'document' } }
      )
      act(() => result.current.handleChange('new XML'))
      let saving!: Promise<boolean>
      await act(async () => {
        saving = result.current.save(persist)
        await Promise.resolve()
      })
      expect(order).toEqual(['new XML', 'save'])
      expect(isCurrentDraft()).toBe(true)
      if (change === 'edit') act(() => result.current.handleChange('newer XML'))
      if (change === 'reload') rerender({ documentId: 'same-id-new-document' })
      expect(isCurrentDraft()).toBe(change === 'unchanged')
      let canLeave: boolean | undefined
      await act(async () => {
        finish(true)
        canLeave = await saving
      })
      expect(canLeave).toBe(change === 'unchanged')
    }
  )

  it('checks the latest canvas before applying a hidden dirty XML draft', async () => {
    let canonical = 'original'
    const readSourceXml = () => canonical
    const onApply = vi.fn()
    const persist = vi.fn(async () => true)
    const { result, rerender } = renderHook(
      ({ sourceXml }) => useXmlDraft({ sourceXml, readSourceXml, documentId: 'document', onApply }),
      { initialProps: { sourceXml: 'original' } }
    )
    act(() => result.current.handleChange('XML edit'))
    canonical = 'new canvas edit'
    // The visual XML projection has not caught up, but this command must fail closed.
    await act(async () => expect(await result.current.save(persist)).toBe(false))
    expect(onApply).not.toHaveBeenCalled()
    expect(persist).not.toHaveBeenCalled()
    rerender({ sourceXml: 'original' })
    expect(result.current.isConflicted).toBe(true)
    expect(result.current.draft).toBe('XML edit')
    act(() => expect(result.current.handleOverwrite()).toBe(true))
    expect(onApply).toHaveBeenCalledExactlyOnceWith('XML edit')
  })

  it('preserves both edits and refuses applying or saving XML over newer canvas changes', async () => {
    const onApply = vi.fn()
    const persist = vi.fn(async () => true)
    const { result, rerender } = renderHook(
      ({ sourceXml }) => useXmlDraft({ sourceXml, documentId: 'document', onApply }),
      { initialProps: { sourceXml: 'original canvas' } }
    )
    act(() => result.current.handleChange('XML edit'))
    rerender({ sourceXml: 'newer canvas edit' })

    act(() => expect(result.current.handleApply()).toBe(false))
    const onApplyRejected = vi.fn()
    await act(async () => expect(await result.current.save(persist, onApplyRejected)).toBe(false))

    expect(onApplyRejected).toHaveBeenCalledOnce()
    expect(onApply).not.toHaveBeenCalled()
    expect(persist).not.toHaveBeenCalled()
    expect(result.current.draft).toBe('XML edit')
    expect(result.current.isDirty).toBe(true)
  })

  it.each(['keep canvas', 'overwrite canvas', 'undo canvas'] as const)(
    'resolves a concurrent XML edit by the author choosing to %s',
    (resolution) => {
      const onApply = vi.fn()
      const { result, rerender } = renderHook(
        ({ sourceXml }) => useXmlDraft({ sourceXml, documentId: 'document', onApply }),
        { initialProps: { sourceXml: 'original' } }
      )
      act(() => result.current.handleChange('XML edit'))
      rerender({ sourceXml: 'canvas edit' })
      expect(result.current.isConflicted).toBe(true)
      if (resolution === 'keep canvas') {
        act(() => result.current.handleReset())
        expect(result.current.draft).toBe('canvas edit')
        expect(onApply).not.toHaveBeenCalled()
      } else {
        if (resolution === 'undo canvas') rerender({ sourceXml: 'original' })
        act(() => {
          const apply =
            resolution === 'overwrite canvas'
              ? result.current.handleOverwrite
              : result.current.handleApply
          expect(apply()).toBe(true)
        })
        expect(onApply).toHaveBeenCalledExactlyOnceWith('XML edit')
      }
      expect(result.current.isDirty).toBe(false)
      expect(result.current.isConflicted).toBe(false)
    }
  )

  it('recognizes when the canvas and XML independently reach the same definition', () => {
    const onApply = vi.fn()
    const { result, rerender } = renderHook(
      ({ sourceXml }) => useXmlDraft({ sourceXml, documentId: 'document', onApply }),
      { initialProps: { sourceXml: 'original' } }
    )
    act(() => result.current.handleChange('same content'))
    rerender({ sourceXml: 'same content' })
    expect(result.current.isDirty).toBe(false)
    expect(result.current.isConflicted).toBe(false)
    expect(result.current.draft).toBe('same content')
    expect(onApply).not.toHaveBeenCalled()
  })

  it('keeps malformed input and its diagnostic until explicitly reset before replacement', () => {
    const { result } = renderHook(() =>
      useXmlDraft({
        sourceXml: '<original/>',
        documentId: 'document',
        onApply: () => {
          throw new Error('invalid XML')
        },
      })
    )
    const replace = vi.fn()
    act(() => {
      result.current.handleChange('<unfinished')
      expect(result.current.handleApply()).toBe(false)
      result.current.beginReplacement()?.(replace)
    })
    expect(replace).not.toHaveBeenCalled()
    expect(result.current).toMatchObject({
      draft: '<unfinished',
      error: 'invalid XML',
      isDirty: true,
    })
    act(() => result.current.handleReset())
    act(() => expect(result.current.beginReplacement()?.(replace)).toBe(true))
    expect(replace).toHaveBeenCalledOnce()
  })

  it('rejects a replacement if XML editing starts after the file chooser opens', () => {
    const { result } = renderHook(() =>
      useXmlDraft({ sourceXml: '<canvas/>', documentId: 'document', onApply: vi.fn() })
    )
    const replace = vi.fn()
    const pending = result.current.beginReplacement()
    act(() => result.current.handleChange('<editing/>'))
    expect(pending?.(replace)).toBe(false)
    expect(replace).not.toHaveBeenCalled()
    expect(result.current).toMatchObject({ draft: '<editing/>', isDirty: true })
  })

  it('ignores callbacks retained by a previous document', async () => {
    const onApply = vi.fn()
    const persist = vi.fn(async () => true)
    const onApplyRejected = vi.fn()
    const { result, rerender } = renderHook(
      ({ documentId, sourceXml }) => useXmlDraft({ documentId, sourceXml, onApply }),
      { initialProps: { documentId: 'old', sourceXml: 'old source' } }
    )
    const previous = result.current
    const replaceOld = previous.beginReplacement()
    rerender({ documentId: 'new', sourceXml: 'new source' })
    act(() => result.current.handleChange('new draft'))
    act(() => previous.handleChange('obsolete event'))
    const replacement = vi.fn()
    expect(replaceOld?.(replacement)).toBe(false)
    expect(previous.beginReplacement()?.(replacement)).toBe(false)
    await act(async () => expect(await previous.save(persist, onApplyRejected)).toBe(false))
    expect(replacement).not.toHaveBeenCalled()
    expect(onApply).not.toHaveBeenCalled()
    expect(persist).not.toHaveBeenCalled()
    expect(onApplyRejected).not.toHaveBeenCalled()
    expect(result.current.draft).toBe('new draft')
    expect(result.current.isDirty).toBe(true)
  })

  it('does not persist when parsing fails', async () => {
    const persist = vi.fn()
    const { result } = renderHook(() =>
      useXmlDraft({
        sourceXml: 'original',
        documentId: 'document',
        onApply: () => {
          throw new Error('invalid XML')
        },
      })
    )
    act(() => result.current.handleChange('invalid'))
    await act(async () => expect(await result.current.save(persist)).toBe(false))
    expect(persist).not.toHaveBeenCalled()
    expect(result.current.isDirty).toBe(true)
  })
})
