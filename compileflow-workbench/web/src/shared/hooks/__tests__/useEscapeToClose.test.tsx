import { fireEvent, render, renderHook, screen } from '@testing-library/react'
import { useState, type KeyboardEvent } from 'react'
import { describe, expect, it, vi } from 'vitest'

import { useEscapeToClose } from '../useEscapeToClose'

function Surface({ name }: { name: string }) {
  const [open, setOpen] = useState(true)
  useEscapeToClose(open, () => setOpen(false))
  return open ? <span>{name}</span> : null
}

describe('Escape surface fallback', () => {
  it('closes only the latest open surface when focus has not entered it', () => {
    render(
      <>
        <Surface name="Underneath" />
        <Surface name="On top" />
      </>
    )

    fireEvent.keyDown(window, { key: 'Escape' })
    expect(screen.queryByText('On top')).not.toBeInTheDocument()
    expect(screen.getByText('Underneath')).toBeInTheDocument()

    fireEvent.keyDown(window, { key: 'Escape' })
    expect(screen.queryByText('Underneath')).not.toBeInTheDocument()
  })

  it.each(['preventDefault', 'stopPropagation'] as const)(
    'leaves the surface open when a nested editor consumes Escape with %s',
    (consume) => {
      const onClose = vi.fn()
      function EditorSurface() {
        useEscapeToClose(true, onClose)
        const onKeyDown = (event: KeyboardEvent<HTMLInputElement>) => {
          if (event.key === 'Escape') event[consume]()
        }
        return <input aria-label="Nested editor" onKeyDown={onKeyDown} />
      }
      render(<EditorSurface />)

      fireEvent.keyDown(screen.getByRole('textbox'), { key: 'Escape' })
      expect(onClose).not.toHaveBeenCalled()
    }
  )

  it('does not cancel a surface while an input composition is being dismissed', () => {
    const onClose = vi.fn()
    renderHook(() => useEscapeToClose(true, onClose))

    fireEvent.keyDown(window, { key: 'Escape', isComposing: true })
    expect(onClose).not.toHaveBeenCalled()
    fireEvent.keyDown(window, { key: 'Escape' })
    expect(onClose).toHaveBeenCalledOnce()
  })

  it('uses the current close action and releases a removed surface', () => {
    const first = vi.fn()
    const current = vi.fn()
    const { rerender, unmount } = renderHook(({ onClose }) => useEscapeToClose(true, onClose), {
      initialProps: { onClose: first },
    })
    rerender({ onClose: current })
    fireEvent.keyDown(window, { key: 'Escape' })
    expect(first).not.toHaveBeenCalled()
    expect(current).toHaveBeenCalledOnce()
    unmount()
    fireEvent.keyDown(window, { key: 'Escape' })
    expect(current).toHaveBeenCalledOnce()
  })
})
