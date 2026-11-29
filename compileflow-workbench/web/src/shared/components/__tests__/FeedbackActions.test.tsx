import { render, screen, waitFor } from '@testing-library/react'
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
    Object.defineProperty(navigator, 'share', {
      configurable: true,
      value: undefined,
    })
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
