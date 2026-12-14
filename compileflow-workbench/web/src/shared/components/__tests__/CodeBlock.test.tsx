import { act, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import CodeBlock from '../CodeBlock'

const messageMock = vi.hoisted(() => ({ success: vi.fn(), error: vi.fn() }))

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
vi.mock('../../contexts/ThemeContext', () => ({ useTheme: () => ({ theme: 'light' }) }))

const originalClipboard = Object.getOwnPropertyDescriptor(navigator, 'clipboard')
const copyButton = () => screen.getByRole('button', { name: 'code.copy' })

function mockClipboard(writeText: (text: string) => Promise<void>) {
  Object.defineProperty(navigator, 'clipboard', {
    configurable: true,
    value: { writeText },
  })
}

beforeEach(() => vi.clearAllMocks())
afterEach(() => {
  if (originalClipboard) {
    Object.defineProperty(navigator, 'clipboard', originalClipboard)
  } else {
    Reflect.deleteProperty(navigator, 'clipboard')
  }
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

describe('CodeBlock', () => {
  it('names the keyboard-accessible scrolling region and visibly labels both actions', () => {
    render(<CodeBlock code="hello" filename="example.bpmn" />)
    const code = screen.getByRole('region', { name: 'example.bpmn' })
    expect(code).toHaveAttribute('tabindex', '0')
    expect(code).toHaveTextContent('hello')
    expect(code.querySelector('.react-syntax-highlighter-line-number')).toHaveStyle({
      color: '#656d7b',
      fontStyle: 'normal',
    })
    expect(copyButton()).toHaveTextContent('code.copy')
    expect(screen.getByRole('button', { name: 'code.download' })).toHaveTextContent('code.download')
  })

  it('copies a named command without offering a script download', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined)
    mockClipboard(writeText)
    const code = './cf check BPMN order "$HOME/Downloads/order.bpmn"'
    render(<CodeBlock code={code} language="bash" copyLabel="Copy command" downloadable={false} />)
    expect(screen.queryByRole('button', { name: 'code.download' })).not.toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: 'Copy command' }))
    await waitFor(() => expect(messageMock.success).toHaveBeenCalledTimes(1))
    expect(writeText).toHaveBeenCalledWith(code)
  })

  it('updates one feedback key for repeated copy operations and failures', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined)
    mockClipboard(writeText)
    render(<CodeBlock code="payload" />)
    fireEvent.click(copyButton())
    await waitFor(() => expect(messageMock.success).toHaveBeenCalledTimes(1))
    fireEvent.click(copyButton())
    await waitFor(() => expect(messageMock.success).toHaveBeenCalledTimes(2))
    const first = messageMock.success.mock.calls[0][0]
    expect(messageMock.success.mock.calls[1][0]).toEqual(first)
    expect(writeText.mock.calls).toEqual([['payload'], ['payload']])

    writeText.mockRejectedValueOnce(new Error('Unavailable'))
    fireEvent.click(copyButton())
    await waitFor(() =>
      expect(messageMock.error).toHaveBeenCalledWith({
        key: first.key,
        content: 'code.copyFailed',
      })
    )
  })

  it('ignores out-of-order copy feedback and a pending copy after unmount', async () => {
    let resolveFirst!: () => void
    let resolveLast!: () => void
    const writeText = vi
      .fn()
      .mockImplementationOnce(() => new Promise<void>((resolve) => (resolveFirst = resolve)))
      .mockResolvedValueOnce(undefined)
      .mockImplementationOnce(() => new Promise<void>((resolve) => (resolveLast = resolve)))
    mockClipboard(writeText)
    const view = render(<CodeBlock code="payload" />)
    fireEvent.click(copyButton())
    fireEvent.click(copyButton())
    await waitFor(() => expect(messageMock.success).toHaveBeenCalledTimes(1))
    await act(async () => resolveFirst())
    expect(messageMock.success).toHaveBeenCalledTimes(1)
    fireEvent.click(copyButton())
    view.unmount()
    await act(async () => resolveLast())
    expect(messageMock.success).toHaveBeenCalledTimes(1)
  })

  it.each([
    ['json', undefined, 'code.json'],
    ['java', undefined, 'code.java'],
    ['xml', 'example.bpmn', 'example.bpmn'],
    ['unknown', undefined, 'code.txt'],
  ])(
    'downloads %s using the correct filename and a stable feedback key',
    (language, filename, expected) => {
      const createObjectUrl = vi.fn(() => 'blob:code')
      const revokeObjectUrl = vi.fn()
      vi.stubGlobal(
        'URL',
        class extends URL {
          static createObjectURL = createObjectUrl
          static revokeObjectURL = revokeObjectUrl
        }
      )
      const names: string[] = []
      vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (
        this: HTMLAnchorElement
      ) {
        names.push(this.download)
      })
      render(<CodeBlock code="payload" language={language} filename={filename} />)
      const download = screen.getByRole('button', { name: 'code.download' })
      fireEvent.click(download)
      fireEvent.click(download)
      expect(names).toEqual([expected, expected])
      expect(createObjectUrl).toHaveBeenCalledTimes(2)
      expect(revokeObjectUrl).toHaveBeenCalledTimes(2)
      expect(messageMock.success.mock.calls[0][0]).toEqual(messageMock.success.mock.calls[1][0])
    }
  )
})
