import { useEffect, useRef } from 'react'

const activeSurfaces: symbol[] = []

/**
 * Handles Escape when focus has not yet entered a portalled surface.
 * Nested controls and dialogs consume the key before this window fallback.
 */
export function useEscapeToClose(open: boolean, onClose: () => void) {
  const onCloseRef = useRef(onClose)

  useEffect(() => {
    onCloseRef.current = onClose
  }, [onClose])

  useEffect(() => {
    if (!open) return

    const surface = Symbol()
    activeSurfaces.push(surface)
    const handleKeyDown = (event: KeyboardEvent) => {
      if (
        event.key !== 'Escape' ||
        event.defaultPrevented ||
        event.isComposing ||
        activeSurfaces[activeSurfaces.length - 1] !== surface
      )
        return
      event.preventDefault()
      event.stopPropagation()
      onCloseRef.current()
    }

    window.addEventListener('keydown', handleKeyDown)
    return () => {
      window.removeEventListener('keydown', handleKeyDown)
      activeSurfaces.splice(activeSurfaces.indexOf(surface), 1)
    }
  }, [open])
}
