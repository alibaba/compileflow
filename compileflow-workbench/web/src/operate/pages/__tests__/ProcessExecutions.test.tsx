import { act, fireEvent, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter, useLocation, useNavigate } from 'react-router-dom'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { getAsyncInvocationDocument, submitAsyncInvocation } from '@/shared/api/processes'
import { renderWithAntd as render } from '@/test/renderWithAntd'

import ProcessExecutions from '../ProcessExecutions'

const host = vi.hoisted(() => ({
  capabilities: { target: 'PROCESS', admissionEnabled: true } as {
    target: string
    admissionEnabled: boolean
  } | null,
  error: null as Error | null,
}))

vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))
vi.mock('@/shared/hooks/useExecutionCapabilities', () => ({
  useExecutionCapabilities: () => ({ ...host, refresh: vi.fn() }),
}))
vi.mock('@/shared/api/processes', () => ({
  getAsyncInvocationDocument: vi.fn(),
  submitAsyncInvocation: vi.fn(),
}))
vi.mock('@/shared/components/CodeBlock', () => ({
  default: ({ code }: { code: string }) => <pre>{code}</pre>,
}))

const id = '5296dccf-5a13-4aef-929c-271f5dce4872'
const exact = '{"amount":1.00,"large":9007199254740993,"zero":-0.0}'
const document = {
  invocationId: id,
  processCode: 'payment.approve',
  status: 'queued' as const,
  maxAttempts: 1,
  json: '{"invocationId":"' + id + '","result":' + exact + '}',
}

function Location() {
  const navigate = useNavigate()
  return (
    <>
      <output aria-label="location">{useLocation().search}</output>
      <button onClick={() => navigate(-1)}>history back</button>
      <button onClick={() => navigate(1)}>history forward</button>
    </>
  )
}

function renderPage(query = '?processCode=payment.approve&version=v1') {
  return render(
    <MemoryRouter initialEntries={['/operate/executions' + query]}>
      <ProcessExecutions />
      <Location />
    </MemoryRouter>
  )
}

beforeEach(() => {
  vi.resetAllMocks()
  host.capabilities = { target: 'PROCESS', admissionEnabled: true }
  host.error = null
  vi.spyOn(crypto, 'randomUUID').mockReturnValue(id)
  vi.mocked(getAsyncInvocationDocument).mockResolvedValue(document)
  vi.mocked(submitAsyncInvocation).mockResolvedValue(document)
})
afterEach(() => vi.restoreAllMocks())

describe('published execution workflow', () => {
  it('preserves exact input, defaults to one attempt, and fences rapid duplicate submits', async () => {
    let finish!: (value: typeof document) => void
    vi.mocked(submitAsyncInvocation).mockImplementation(
      () =>
        new Promise((resolve) => {
          finish = resolve
        })
    )
    renderPage()
    fireEvent.change(screen.getByLabelText('durable.params'), { target: { value: exact } })
    const submit = screen.getByRole('button', { name: 'executions.submit' })
    fireEvent.click(submit)
    fireEvent.click(submit)
    await waitFor(() => expect(submitAsyncInvocation).toHaveBeenCalledOnce())
    expect(submitAsyncInvocation).toHaveBeenCalledWith('payment.approve', {
      invocationId: id,
      routing: { version: 'v1' },
      paramsJson: exact,
      maxAttempts: 1,
    })
    await waitFor(() =>
      expect(screen.getByLabelText('location')).toHaveTextContent('invocationId=' + id)
    )
    expect(screen.getByText('executions.reserved')).toBeVisible()
    expect(getAsyncInvocationDocument).not.toHaveBeenCalled()
    expect(screen.getByRole('button', { name: 'executions.new' })).toBeDisabled()
    finish(document)
    await screen.findByText('executions.observed')
    expect(screen.getByText(document.json)).toBeVisible()
    expect(getAsyncInvocationDocument).toHaveBeenCalledWith(id, expect.any(AbortSignal))
    expect(submitAsyncInvocation).toHaveBeenCalledOnce()
    expect(crypto.randomUUID).toHaveBeenCalledOnce()
  })

  it('reserves one identity when form validation completes twice after an immediate response', async () => {
    const { container } = renderPage()
    const form = container.querySelector('form')!
    fireEvent.submit(form)
    fireEvent.submit(form)
    await screen.findByText('executions.observed')
    expect(submitAsyncInvocation).toHaveBeenCalledOnce()
    expect(crypto.randomUUID).toHaveBeenCalledOnce()
  })

  it('allows normal browser Back to return to an actionable new form after a completed submission', async () => {
    const secondId = '6296dccf-5a13-4aef-929c-271f5dce4872'
    vi.spyOn(crypto, 'randomUUID').mockReturnValueOnce(id).mockReturnValueOnce(secondId)
    renderPage()
    const user = userEvent.setup()
    await user.dblClick(screen.getByRole('button', { name: 'executions.submit' }))
    await screen.findByText('executions.observed')
    expect(submitAsyncInvocation).toHaveBeenCalledOnce()
    await user.click(screen.getByRole('button', { name: 'history back' }))
    await screen.findByRole('button', { name: 'executions.submit' })
    await user.click(screen.getByRole('button', { name: 'executions.submit' }))
    await waitFor(() => expect(submitAsyncInvocation).toHaveBeenCalledTimes(2))
    expect(vi.mocked(submitAsyncInvocation).mock.calls[1][1].invocationId).toBe(secondId)
  })

  it('keeps the observed URL identity when a different submission finishes after browser navigation', async () => {
    const previousId = '7296dccf-5a13-4aef-929c-271f5dce4872'
    const previous = { ...document, invocationId: previousId, json: '{"observed":"previous"}' }
    vi.mocked(getAsyncInvocationDocument)
      .mockResolvedValueOnce(previous)
      .mockResolvedValueOnce(previous)
      .mockRejectedValue(new Error('read unavailable'))
    let finish!: (value: typeof document) => void
    vi.mocked(submitAsyncInvocation).mockImplementation(
      () =>
        new Promise((resolve) => {
          finish = resolve
        })
    )
    renderPage('?invocationId=' + previousId + '&processCode=payment.approve')
    await screen.findByText(previous.json)
    fireEvent.click(screen.getByRole('button', { name: 'executions.new' }))
    fireEvent.change(screen.getByLabelText('durable.target'), { target: { value: 'v1' } })
    fireEvent.click(screen.getByRole('button', { name: 'executions.submit' }))
    await waitFor(() => expect(submitAsyncInvocation).toHaveBeenCalledOnce())
    await waitFor(() =>
      expect(screen.getByLabelText('location')).toHaveTextContent('invocationId=' + id)
    )
    fireEvent.click(screen.getByRole('button', { name: 'history back' }))
    fireEvent.click(screen.getByRole('button', { name: 'history back' }))
    await screen.findByText(previous.json)
    await act(async () => {
      finish(document)
    })
    expect(screen.getByLabelText('location')).toHaveTextContent('invocationId=' + previousId)
    expect(screen.getByText(previous.json)).toBeVisible()
    expect(getAsyncInvocationDocument).toHaveBeenCalledTimes(2)
    expect(submitAsyncInvocation).toHaveBeenCalledOnce()
  })

  it('submits the explicitly selected Alias without a Version or fallback', async () => {
    renderPage()
    fireEvent.click(screen.getByRole('radio', { name: 'Alias' }))
    fireEvent.change(screen.getByLabelText('durable.target'), {
      target: { value: 'release-green' },
    })
    fireEvent.click(screen.getByRole('button', { name: 'executions.submit' }))
    await waitFor(() => expect(submitAsyncInvocation).toHaveBeenCalledOnce())
    expect(vi.mocked(submitAsyncInvocation).mock.calls[0][1].routing).toEqual({
      alias: 'release-green',
    })
  })
  it('keeps a lost response and a first 404 uncertain, then queries the same ID without resubmitting', async () => {
    vi.mocked(submitAsyncInvocation).mockRejectedValue(new Error('response lost'))
    vi.mocked(getAsyncInvocationDocument).mockRejectedValueOnce(new Error('404'))
    renderPage()
    fireEvent.click(screen.getByRole('button', { name: 'executions.submit' }))
    await screen.findByText('executions.readFailed')
    expect(screen.getByText('executions.unknown')).toBeVisible()
    expect(screen.getByLabelText('location')).toHaveTextContent('invocationId=' + id)
    expect(submitAsyncInvocation).toHaveBeenCalledOnce()
    fireEvent.click(screen.getByRole('button', { name: 'executions.query' }))
    await screen.findByText('executions.observed')
    expect(getAsyncInvocationDocument).toHaveBeenCalledTimes(2)
    expect(submitAsyncInvocation).toHaveBeenCalledOnce()
  })

  it('refreshing an invocation URL only reads that identity', async () => {
    renderPage('?invocationId=' + id)
    await screen.findByText('executions.observed')
    expect(getAsyncInvocationDocument).toHaveBeenCalledWith(id, expect.any(AbortSignal))
    expect(submitAsyncInvocation).not.toHaveBeenCalled()
    expect(crypto.randomUUID).not.toHaveBeenCalled()
    expect(screen.getByRole('link', { name: 'executions.ledger' })).toHaveAttribute(
      'href',
      '/operate/monitoring'
    )
  })
  it('requires an explicit new execution action before returning to the submission form', async () => {
    renderPage('?invocationId=' + id + '&processCode=payment.approve')
    await screen.findByText('executions.observed')
    fireEvent.click(screen.getByRole('button', { name: 'executions.new' }))
    expect(screen.getByLabelText('location')).not.toHaveTextContent('invocationId=')
    expect(screen.getByRole('button', { name: 'executions.submit' })).toBeVisible()
    expect(submitAsyncInvocation).not.toHaveBeenCalled()
  })

  it.each(['[]', 'null', '{"unfinished":'])(
    'rejects %s before allocating an identity',
    async (paramsJson) => {
      renderPage()
      fireEvent.change(screen.getByLabelText('durable.params'), { target: { value: paramsJson } })
      fireEvent.click(screen.getByRole('button', { name: 'executions.submit' }))
      await waitFor(() =>
        expect(window.document.querySelector('.ant-alert-error')).toBeInTheDocument()
      )
      expect(submitAsyncInvocation).not.toHaveBeenCalled()
      expect(crypto.randomUUID).not.toHaveBeenCalled()
    }
  )

  it('never guesses a target after capability discovery fails', () => {
    host.capabilities = null
    host.error = new Error('capability discovery failed')
    renderPage()
    expect(screen.getByRole('button', { name: 'executions.submit' })).toBeDisabled()
    expect(submitAsyncInvocation).not.toHaveBeenCalled()
  })

  it('uses a Durable entry link for a Durable host and does not submit a Process invocation', () => {
    host.capabilities = { target: 'DURABLE', admissionEnabled: true }
    renderPage()
    expect(screen.getByRole('button', { name: 'executions.submit' })).toBeDisabled()
    expect(screen.getByRole('link', { name: 'durable.title' })).toHaveAttribute(
      'href',
      '/operate/durable-runs'
    )
    expect(submitAsyncInvocation).not.toHaveBeenCalled()
  })
})
