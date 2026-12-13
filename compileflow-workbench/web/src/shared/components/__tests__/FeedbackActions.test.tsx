import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { App } from 'antd'
import type { MessageInstance } from 'antd/es/message/interface'
import { vi } from 'vitest'

import FeedbackActions from '../FeedbackActions'

// Mock App.useApp while retaining App as the provider used by the component.
const messageMock: MessageInstance = {
  error: vi.fn(),
  info: vi.fn(),
  success: vi.fn(),
  warning: vi.fn(),
  loading: vi.fn(),
  open: vi.fn(),
  destroy: vi.fn(),
  context: null as unknown,
} as unknown as MessageInstance

vi.mock('antd', async (importOriginal) => {
  const actual = await importOriginal<typeof import('antd')>()
  return {
    ...actual,
    App: Object.assign(actual.App, {
      useApp: () => ({ message: messageMock }),
    }),
  }
})

vi.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (key: string) => key,
  }),
}))

describe('FeedbackActions', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    localStorage.clear()
    Object.defineProperty(navigator, 'share', {
      configurable: true,
      value: undefined,
    })
  })

  it.each([
    ['feedback.helpful', 'feedback.likeSuccess', 'feedback.likeCancelled'],
    ['feedback.notHelpful', 'feedback.dislikeSuccess', 'feedback.dislikeCancelled'],
    ['feedback.bookmark', 'feedback.bookmarkAdded', 'feedback.bookmarkRemoved'],
  ])('keeps the %s accessible name stable while toggling', async (label, selected, cleared) => {
    render(
      <App>
        <FeedbackActions exampleId="example-1" exampleTitle="Example" />
      </App>
    )
    const button = screen.getByRole('button', { name: label })
    const notify = label === 'feedback.notHelpful' ? messageMock.info : messageMock.success
    expect(button).toHaveAttribute('aria-pressed', 'false')
    await userEvent.click(button)
    expect(button).toHaveAccessibleName(label)
    expect(button).toHaveAttribute('aria-pressed', 'true')
    expect(notify).toHaveBeenLastCalledWith(selected)
    if (label === 'feedback.bookmark') {
      await userEvent.hover(button)
      expect(await screen.findByRole('tooltip')).toHaveTextContent(label)
    }

    await userEvent.click(button)
    expect(button).toHaveAccessibleName(label)
    expect(button).toHaveAttribute('aria-pressed', 'false')
    expect(notify).toHaveBeenLastCalledWith(cleared)
  })

  it('replaces the vote even before another tab update has reached the component', async () => {
    render(
      <App>
        <FeedbackActions exampleId="example-1" exampleTitle="Example" />
      </App>
    )
    localStorage.setItem('compileflow:feedback:vote:example-1', 'dislike')
    await userEvent.click(screen.getByRole('button', { name: 'feedback.helpful' }))
    expect(localStorage.getItem('compileflow:feedback:vote:example-1')).toBe('like')
    expect(localStorage.getItem('compileflow:feedback:like:example-1')).toBeNull()
    expect(localStorage.getItem('compileflow:feedback:dislike:example-1')).toBeNull()
    expect(screen.getByRole('button', { name: 'feedback.helpful' })).toHaveAttribute(
      'aria-pressed',
      'true'
    )
  })

  it('synchronizes feedback and bookmarks from another tab without writing them back', async () => {
    render(
      <App>
        <FeedbackActions exampleId="example-1" exampleTitle="Example" />
      </App>
    )
    localStorage.setItem('compileflow:feedback:vote:example-1', 'like')
    localStorage.setItem('compileflow:feedback:favorite:example-1', 'true')
    const setItem = vi.spyOn(localStorage, 'setItem')
    try {
      await act(() =>
        window.dispatchEvent(
          new StorageEvent('storage', {
            key: 'compileflow:feedback:vote:example-1',
            newValue: 'like',
          })
        )
      )
      expect(screen.getByRole('button', { name: 'feedback.helpful' })).toHaveAttribute(
        'aria-pressed',
        'true'
      )
      expect(screen.getByRole('button', { name: 'feedback.bookmark' })).toHaveAttribute(
        'aria-pressed',
        'true'
      )
      expect(setItem).not.toHaveBeenCalled()
      localStorage.clear()
      await act(() =>
        window.dispatchEvent(new StorageEvent('storage', { key: null, newValue: null }))
      )
      expect(screen.getByRole('button', { name: 'feedback.helpful' })).toHaveAttribute(
        'aria-pressed',
        'false'
      )
      expect(screen.getByRole('button', { name: 'feedback.bookmark' })).toHaveAttribute(
        'aria-pressed',
        'false'
      )
    } finally {
      setItem.mockRestore()
    }
  })

  it.each([
    { name: 'like only', liked: true, disliked: false, expected: 'like' },
    { name: 'dislike only', liked: false, disliked: true, expected: 'dislike' },
    { name: 'conflicting selections', liked: true, disliked: true, expected: 'none' },
  ])('reads legacy $name and migrates the next explicit selection', async (legacy) => {
    localStorage.setItem('compileflow:feedback:like:example-1', String(legacy.liked))
    localStorage.setItem('compileflow:feedback:dislike:example-1', String(legacy.disliked))
    render(
      <App>
        <FeedbackActions exampleId="example-1" exampleTitle="Example" />
      </App>
    )

    const likeButton = screen.getByRole('button', {
      name: 'feedback.helpful',
    })
    const dislikeButton = screen.getByRole('button', {
      name: 'feedback.notHelpful',
    })
    expect(likeButton).toHaveAttribute('aria-pressed', String(legacy.expected === 'like'))
    expect(dislikeButton).toHaveAttribute('aria-pressed', String(legacy.expected === 'dislike'))
    // Reading old data must not race a newer vote with an automatic migration write.
    expect(localStorage.getItem('compileflow:feedback:vote:example-1')).toBeNull()

    await userEvent.click(likeButton)
    expect(localStorage.getItem('compileflow:feedback:vote:example-1')).toBe(
      legacy.expected === 'like' ? 'none' : 'like'
    )
    expect(localStorage.getItem('compileflow:feedback:like:example-1')).toBeNull()
    expect(localStorage.getItem('compileflow:feedback:dislike:example-1')).toBeNull()
  })

  it.each(['none', 'invalid'])(
    'keeps the canonical %s vote authoritative over old flags',
    (vote) => {
      localStorage.setItem('compileflow:feedback:vote:example-1', vote)
      localStorage.setItem('compileflow:feedback:like:example-1', 'true')
      render(
        <App>
          <FeedbackActions exampleId="example-1" exampleTitle="Example" />
        </App>
      )

      expect(screen.getByRole('button', { name: 'feedback.helpful' })).toHaveAttribute(
        'aria-pressed',
        'false'
      )
      expect(screen.getByRole('button', { name: 'feedback.notHelpful' })).toHaveAttribute(
        'aria-pressed',
        'false'
      )
    }
  )

  it('converges to one vote when an opposing tab writes during a click', async () => {
    const voteKey = 'compileflow:feedback:vote:example-1'
    const favoriteKey = 'compileflow:feedback:favorite:example-1'
    localStorage.setItem(favoriteKey, 'true')
    const first = render(
      <App>
        <FeedbackActions exampleId="example-1" exampleTitle="Example" />
      </App>
    )
    const second = render(
      <App>
        <FeedbackActions exampleId="example-1" exampleTitle="Example" />
      </App>
    )
    const secondDislike = within(second.container).getByRole('button', {
      name: 'feedback.notHelpful',
    })
    const persist = localStorage.setItem.bind(localStorage)
    const committedVotes: string[] = []
    let interleaved = false
    const setItem = vi
      .spyOn(localStorage, 'setItem')
      .mockImplementation((key: string, value: string) => {
        if (key === voteKey && value === 'like' && !interleaved) {
          interleaved = true
          // Pause A before its atomic write; B commits an opposing intent first.
          fireEvent.click(secondDislike)
        }
        persist(key, value)
        if (key === voteKey) committedVotes.push(value)
      })

    try {
      fireEvent.click(within(first.container).getByRole('button', { name: 'feedback.helpful' }))
      expect(committedVotes).toEqual(['dislike', 'like'])
      expect(setItem.mock.calls.every(([key]) => key === voteKey)).toBe(true)
      expect(localStorage.getItem(voteKey)).toBe('like')
      await act(() =>
        window.dispatchEvent(new StorageEvent('storage', { key: voteKey, newValue: 'like' }))
      )
      for (const view of [first, second]) {
        const buttons = within(view.container)
        expect(buttons.getByRole('button', { name: 'feedback.helpful' })).toHaveAttribute(
          'aria-pressed',
          'true'
        )
        expect(buttons.getByRole('button', { name: 'feedback.notHelpful' })).toHaveAttribute(
          'aria-pressed',
          'false'
        )
        expect(buttons.getByRole('button', { name: 'feedback.bookmark' })).toHaveAttribute(
          'aria-pressed',
          'true'
        )
      }
      expect(localStorage.getItem(favoriteKey)).toBe('true')
    } finally {
      setItem.mockRestore()
    }
  })

  it('keeps feedback usable when storing the vote fails', async () => {
    render(
      <App>
        <FeedbackActions exampleId="example-1" exampleTitle="Example" />
      </App>
    )
    const setItem = vi.spyOn(localStorage, 'setItem').mockImplementation(() => {
      throw new Error('storage unavailable')
    })
    try {
      await userEvent.click(screen.getByRole('button', { name: 'feedback.helpful' }))
      expect(setItem).toHaveBeenCalledWith('compileflow:feedback:vote:example-1', 'like')
      expect(localStorage.getItem('compileflow:feedback:vote:example-1')).toBeNull()
      expect(screen.getByRole('button', { name: 'feedback.helpful' })).toHaveAttribute(
        'aria-pressed',
        'true'
      )
      expect(screen.getByRole('button', { name: 'feedback.notHelpful' })).toHaveAttribute(
        'aria-pressed',
        'false'
      )
    } finally {
      setItem.mockRestore()
    }
  })

  it('reports success only after the clipboard write succeeds', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined)
    Object.defineProperty(navigator, 'clipboard', {
      configurable: true,
      value: { writeText },
    })

    render(
      <App>
        <FeedbackActions exampleId="example-1" exampleTitle="Example" />
      </App>
    )

    await userEvent.click(screen.getByRole('button', { name: 'feedback.share' }))

    await waitFor(() => {
      expect(writeText).toHaveBeenCalledWith(window.location.href)
      expect(messageMock.success).toHaveBeenCalledWith('feedback.linkCopied')
    })
    expect(messageMock.error).not.toHaveBeenCalled()
  })

  it('keeps the original shared URL when native sharing fails after example navigation', async () => {
    const originalUrl = window.location.href
    const firstPath = '/learn/examples/first'
    const secondPath = '/learn/examples/second'
    let rejectShare!: (error: Error) => void
    const share = vi.fn(
      () =>
        new Promise<void>((_resolve, reject) => {
          rejectShare = reject
        })
    )
    const writeText = vi.fn().mockResolvedValue(undefined)
    Object.defineProperty(navigator, 'share', { configurable: true, value: share })
    Object.defineProperty(navigator, 'clipboard', {
      configurable: true,
      value: { writeText },
    })
    window.history.replaceState(null, '', firstPath)
    const sharedUrl = window.location.href
    const page = render(
      <App>
        <FeedbackActions key="first" exampleId="first" exampleTitle="First example" />
      </App>
    )

    try {
      await userEvent.click(screen.getByRole('button', { name: 'feedback.share' }))
      expect(share).toHaveBeenCalledWith({
        title: 'First example',
        text: 'CompileFlow: First example',
        url: sharedUrl,
      })
      // ExampleDetail remounts this component by example ID during route navigation.
      window.history.replaceState(null, '', secondPath)
      page.rerender(
        <App>
          <FeedbackActions key="second" exampleId="second" exampleTitle="Second example" />
        </App>
      )
      rejectShare(new Error('Native sharing failed'))

      await waitFor(() => expect(writeText).toHaveBeenCalledOnce())
      expect(writeText).toHaveBeenCalledWith(sharedUrl)
      expect(messageMock.success).toHaveBeenCalledWith('feedback.linkCopied')
    } finally {
      page.unmount()
      window.history.replaceState(null, '', originalUrl)
    }
  })

  it('reports a clipboard failure instead of claiming the link was copied', async () => {
    const writeText = vi.fn().mockRejectedValue(new Error('clipboard denied'))
    Object.defineProperty(navigator, 'clipboard', {
      configurable: true,
      value: { writeText },
    })

    render(
      <App>
        <FeedbackActions exampleId="example-1" exampleTitle="Example" />
      </App>
    )

    await userEvent.click(screen.getByRole('button', { name: 'feedback.share' }))

    await waitFor(() => {
      expect(messageMock.error).toHaveBeenCalledWith('feedback.copyFailed')
    })
    expect(messageMock.success).not.toHaveBeenCalled()
  })
})
