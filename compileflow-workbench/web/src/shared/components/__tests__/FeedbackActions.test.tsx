import { act, fireEvent, render, screen, within } from '@testing-library/react'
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
  })

  it.each([
    ['feedback.helpful', 'feedback.likeSuccess', 'feedback.likeCancelled'],
    ['feedback.notHelpful', 'feedback.dislikeSuccess', 'feedback.dislikeCancelled'],
  ])('keeps the %s accessible name stable while toggling', async (label, selected, cleared) => {
    render(
      <App>
        <FeedbackActions exampleId="example-1" />
      </App>
    )
    const button = screen.getByRole('button', { name: label })
    const notify = label === 'feedback.notHelpful' ? messageMock.info : messageMock.success
    expect(button).toHaveAttribute('aria-pressed', 'false')
    await userEvent.click(button)
    expect(button).toHaveAccessibleName(label)
    expect(button).toHaveAttribute('aria-pressed', 'true')
    expect(notify).toHaveBeenLastCalledWith(selected)
    await userEvent.click(button)
    expect(button).toHaveAccessibleName(label)
    expect(button).toHaveAttribute('aria-pressed', 'false')
    expect(notify).toHaveBeenLastCalledWith(cleared)
  })

  it('replaces the vote even before another tab update has reached the component', async () => {
    render(
      <App>
        <FeedbackActions exampleId="example-1" />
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

  it('synchronizes feedback from another tab without writing them back', async () => {
    render(
      <App>
        <FeedbackActions exampleId="example-1" />
      </App>
    )
    localStorage.setItem('compileflow:feedback:vote:example-1', 'like')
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
      expect(setItem).not.toHaveBeenCalled()
      localStorage.clear()
      await act(() =>
        window.dispatchEvent(new StorageEvent('storage', { key: null, newValue: null }))
      )
      expect(screen.getByRole('button', { name: 'feedback.helpful' })).toHaveAttribute(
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
        <FeedbackActions exampleId="example-1" />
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
          <FeedbackActions exampleId="example-1" />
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
        <FeedbackActions exampleId="example-1" />
      </App>
    )
    const second = render(
      <App>
        <FeedbackActions exampleId="example-1" />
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
      }
      expect(localStorage.getItem(favoriteKey)).toBe('true')
    } finally {
      setItem.mockRestore()
    }
  })

  it('keeps feedback usable when storing the vote fails', async () => {
    render(
      <App>
        <FeedbackActions exampleId="example-1" />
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
})
