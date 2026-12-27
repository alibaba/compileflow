import { act, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { App } from 'antd'
import { HashRouter, MemoryRouter } from 'react-router-dom'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import ExampleActions from '../ExampleActions'

const messageMock = vi.hoisted(() => ({ error: vi.fn(), success: vi.fn() }))

vi.mock('antd', async (importOriginal) => {
  const actual = await importOriginal<typeof import('antd')>()
  return {
    ...actual,
    App: Object.assign(actual.App, { useApp: () => ({ message: messageMock }) }),
  }
})

vi.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}))

const marker = 'compileflow:feedback:favorite:example-1'
const bookmarkButton = () => screen.getByRole('button', { name: 'exampleActions.bookmark' })

function mountActions() {
  return render(
    <App>
      <MemoryRouter>
        <ExampleActions exampleId="example-1" exampleTitle="Example" />
      </MemoryRouter>
    </App>
  )
}

beforeEach(() => {
  vi.clearAllMocks()
  localStorage.clear()
  Object.defineProperty(navigator, 'share', { configurable: true, value: undefined })
})
afterEach(() => vi.restoreAllMocks())

describe('ExampleActions', () => {
  it('keeps the accessible bookmark name stable and exposes the bookmark list', async () => {
    mountActions()
    expect(bookmarkButton()).toHaveAttribute('aria-pressed', 'false')
    await userEvent.click(bookmarkButton())
    expect(bookmarkButton()).toHaveAttribute('aria-pressed', 'true')
    expect(localStorage.getItem(marker)).toBe('true')
    expect(messageMock.success).toHaveBeenLastCalledWith('exampleActions.bookmarkAdded')
    expect(screen.getByRole('link', { name: 'exampleActions.viewBookmarks' })).toHaveAttribute(
      'href',
      '/learn/examples?bookmarked=1'
    )

    await userEvent.click(bookmarkButton())
    expect(bookmarkButton()).toHaveAttribute('aria-pressed', 'false')
    expect(localStorage.getItem(marker)).toBeNull()
    expect(messageMock.success).toHaveBeenLastCalledWith('exampleActions.bookmarkRemoved')
  })

  it.each(['setItem', 'removeItem'] as const)(
    'retains the confirmed state and reports a failed %s without success',
    async (method) => {
      const wasBookmarked = method === 'removeItem'
      if (wasBookmarked) localStorage.setItem(marker, 'true')
      mountActions()
      const write = vi.spyOn(localStorage, method).mockImplementation(() => {
        throw new DOMException('Storage write failed', 'QuotaExceededError')
      })

      await userEvent.click(bookmarkButton())
      expect(bookmarkButton()).toHaveAttribute('aria-pressed', String(wasBookmarked))
      expect(localStorage.getItem(marker)).toBe(wasBookmarked ? 'true' : null)
      expect(messageMock.error).toHaveBeenCalledWith('exampleActions.bookmarkSaveFailed')
      expect(messageMock.success).not.toHaveBeenCalled()
      write.mockRestore()
    }
  )

  it('disables an unknown bookmark state and lets the user retry while sharing remains usable', async () => {
    localStorage.setItem(marker, 'true')
    const read = vi.spyOn(localStorage, 'getItem').mockImplementation(() => {
      throw new DOMException('Blocked', 'SecurityError')
    })
    mountActions()

    expect(screen.getByText('examples.bookmarksUnavailable')).toBeVisible()
    expect(bookmarkButton()).toBeDisabled()
    expect(bookmarkButton()).not.toHaveAttribute('aria-pressed')
    expect(screen.getByRole('button', { name: 'exampleActions.share' })).toBeEnabled()

    read.mockRestore()
    await userEvent.click(screen.getByRole('button', { name: 'common.retry' }))
    expect(bookmarkButton()).toBeEnabled()
    expect(bookmarkButton()).toHaveAttribute('aria-pressed', 'true')
    expect(screen.queryByText('examples.bookmarksUnavailable')).not.toBeInTheDocument()
  })

  it('builds the bookmark link through the standalone hash router', () => {
    render(
      <App>
        <HashRouter>
          <ExampleActions exampleId="example-1" exampleTitle="Example" />
        </HashRouter>
      </App>
    )

    expect(screen.getByRole('link', { name: 'exampleActions.viewBookmarks' })).toHaveAttribute(
      'href',
      '#/learn/examples?bookmarked=1'
    )
  })

  it('reports clipboard success only after the write completes', async () => {
    let finish!: () => void
    const writeText = vi.fn(
      () =>
        new Promise<void>((resolve) => {
          finish = resolve
        })
    )
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: { writeText } })
    mountActions()
    await userEvent.click(screen.getByRole('button', { name: 'exampleActions.share' }))

    expect(writeText).toHaveBeenCalledWith(window.location.href)
    expect(messageMock.success).not.toHaveBeenCalled()
    await act(async () => finish())
    expect(messageMock.success).toHaveBeenCalledWith('exampleActions.linkCopied')
  })

  it('keeps the original URL when native sharing fails after navigation', async () => {
    const originalUrl = window.location.href
    let rejectShare!: (error: Error) => void
    const share = vi.fn(
      () =>
        new Promise<void>((_resolve, reject) => {
          rejectShare = reject
        })
    )
    const writeText = vi.fn().mockResolvedValue(undefined)
    Object.defineProperty(navigator, 'share', { configurable: true, value: share })
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: { writeText } })
    window.history.replaceState(null, '', '/learn/examples/first')
    const sharedUrl = window.location.href
    const page = render(
      <App>
        <MemoryRouter>
          <ExampleActions key="first" exampleId="first" exampleTitle="First example" />
        </MemoryRouter>
      </App>
    )

    try {
      await userEvent.click(screen.getByRole('button', { name: 'exampleActions.share' }))
      expect(share).toHaveBeenCalledWith({
        title: 'First example',
        text: 'CompileFlow: First example',
        url: sharedUrl,
      })
      window.history.replaceState(null, '', '/learn/examples/second')
      page.rerender(
        <App>
          <MemoryRouter>
            <ExampleActions key="second" exampleId="second" exampleTitle="Second example" />
          </MemoryRouter>
        </App>
      )
      await act(async () => rejectShare(new Error('Native sharing failed')))
      await waitFor(() => expect(writeText).toHaveBeenCalledWith(sharedUrl))
      expect(messageMock.success).toHaveBeenCalledWith('exampleActions.linkCopied')
    } finally {
      page.unmount()
      window.history.replaceState(null, '', originalUrl)
    }
  })

  it('does not copy or report failure when native sharing is cancelled', async () => {
    const share = vi.fn().mockRejectedValue(new DOMException('Cancelled', 'AbortError'))
    const writeText = vi.fn()
    Object.defineProperty(navigator, 'share', { configurable: true, value: share })
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: { writeText } })
    mountActions()

    await userEvent.click(screen.getByRole('button', { name: 'exampleActions.share' }))
    expect(share).toHaveBeenCalledOnce()
    expect(writeText).not.toHaveBeenCalled()
    expect(messageMock.success).not.toHaveBeenCalled()
    expect(messageMock.error).not.toHaveBeenCalled()
  })

  it('reports a clipboard failure instead of claiming that the link was copied', async () => {
    const writeText = vi.fn().mockRejectedValue(new Error('Denied'))
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: { writeText } })
    mountActions()
    await userEvent.click(screen.getByRole('button', { name: 'exampleActions.share' }))

    await waitFor(() => {
      expect(messageMock.error).toHaveBeenCalledWith('exampleActions.copyFailed')
    })
    expect(messageMock.success).not.toHaveBeenCalled()
  })
})
