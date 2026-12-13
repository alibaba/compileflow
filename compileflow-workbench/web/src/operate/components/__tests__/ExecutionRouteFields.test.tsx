import { act, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { Button, Form } from 'antd'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { listPublishedProcesses, listProcessVersions } from '@/shared/api/processes'
import { renderWithAntd as render } from '@/test/renderWithAntd'

import { ExecutionRouteFields } from '../ExecutionRouteFields'

vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))
vi.mock('@/shared/api/processes', () => ({
  listPublishedProcesses: vi.fn(),
  listProcessVersions: vi.fn(),
}))
vi.mock('@/shared/i18n/dateTime', () => ({ formatDateTime: () => '2026-12-11' }))

const submit = vi.fn()

function renderForm() {
  return render(
    <Form
      initialValues={{ processCode: 'old.flow', selector: 'version', target: 'old-v1' }}
      onFinish={submit}
    >
      <ExecutionRouteFields />
      <Button htmlType="submit">Submit</Button>
    </Form>
  )
}

beforeEach(() => {
  vi.resetAllMocks()
})

describe('published execution choices', () => {
  it('lazily browses published identities and selects an explicit version without admitting work', async () => {
    vi.mocked(listPublishedProcesses)
      .mockResolvedValueOnce({ codes: ['first.flow'], nextCursor: 'page-2', hasMore: true })
      .mockResolvedValueOnce({ codes: ['archived.flow'], nextCursor: null, hasMore: false })
    vi.mocked(listProcessVersions).mockResolvedValue({
      data: [
        {
          processCode: 'archived.flow',
          version: 'exact-hash',
          modelType: 'TBBPM',
          createdAt: '2026-12-11T00:00:00Z',
          changelog: 'Frozen version',
          publishedBy: 'local',
        },
      ],
      nextCursor: null,
      hasMore: false,
    })
    renderForm()
    expect(listPublishedProcesses).not.toHaveBeenCalled()
    expect(listProcessVersions).not.toHaveBeenCalled()
    fireEvent.click(screen.getByRole('button', { name: 'executions.chooseProcess' }))
    const dialog = await screen.findByRole('dialog')
    await within(dialog).findByRole('button', { name: 'first.flow' })
    fireEvent.click(within(dialog).getByRole('button', { name: 'executions.moreChoices' }))
    const archived = await within(dialog).findByRole('button', { name: 'archived.flow' })
    await waitFor(() => expect(archived).toBeEnabled())
    fireEvent.click(archived)
    expect(listPublishedProcesses).toHaveBeenLastCalledWith(
      expect.objectContaining({ cursor: 'page-2' })
    )
    expect(screen.getByLabelText('durable.code')).toHaveValue('archived.flow')
    expect(screen.getByLabelText('durable.target')).toHaveValue('')
    fireEvent.click(screen.getByRole('button', { name: 'executions.chooseVersion' }))
    const version = await screen.findByRole('button', { name: 'exact-hash' })
    await waitFor(() => expect(version).toBeEnabled())
    fireEvent.click(version)
    expect(listProcessVersions).toHaveBeenCalledWith(
      'archived.flow',
      expect.objectContaining({ limit: 30 })
    )
    await waitFor(() => expect(screen.getByLabelText('durable.target')).toHaveValue('exact-hash'))
    expect(submit).not.toHaveBeenCalled()
    fireEvent.click(screen.getByRole('button', { name: 'Submit' }))
    await waitFor(() =>
      expect(submit).toHaveBeenCalledWith({
        processCode: 'archived.flow',
        selector: 'version',
        target: 'exact-hash',
      })
    )
  })

  it('retries the failed page without discarding confirmed choices or changing the form', async () => {
    vi.mocked(listPublishedProcesses)
      .mockResolvedValueOnce({ codes: ['first.flow'], nextCursor: 'page-2', hasMore: true })
      .mockRejectedValueOnce(new Error('page unavailable'))
      .mockResolvedValueOnce({
        codes: ['first.flow', 'second.flow'],
        nextCursor: null,
        hasMore: false,
      })
    renderForm()
    fireEvent.click(screen.getByRole('button', { name: 'executions.chooseProcess' }))
    const dialog = await screen.findByRole('dialog')
    const first = await within(dialog).findByRole('button', { name: 'first.flow' })
    fireEvent.click(within(dialog).getByRole('button', { name: 'executions.moreChoices' }))
    await within(dialog).findByText('executions.catalogUnavailable')
    expect(first).toBeEnabled()
    expect(screen.getByLabelText('durable.code')).toHaveValue('old.flow')
    expect(screen.getByLabelText('durable.target')).toHaveValue('old-v1')
    fireEvent.click(within(dialog).getByRole('button', { name: 'common.retry' }))
    await within(dialog).findByRole('button', { name: 'second.flow' })
    expect(
      vi.mocked(listPublishedProcesses).mock.calls.map(([options]) => options?.cursor)
    ).toEqual([undefined, 'page-2', 'page-2'])
    expect(within(dialog).getAllByRole('button', { name: 'first.flow' })).toHaveLength(1)
    expect(first).toBeEnabled()
    expect(submit).not.toHaveBeenCalled()
  })

  it('discards a pending prefix result when a newer search finishes first', async () => {
    let resolveOld!: (page: Awaited<ReturnType<typeof listPublishedProcesses>>) => void
    vi.mocked(listPublishedProcesses)
      .mockResolvedValueOnce({ codes: ['first.flow'], nextCursor: null, hasMore: false })
      .mockReturnValueOnce(
        new Promise((resolve) => {
          resolveOld = resolve
        })
      )
      .mockResolvedValueOnce({ codes: ['current.flow'], nextCursor: null, hasMore: false })
    renderForm()
    fireEvent.click(screen.getByRole('button', { name: 'executions.chooseProcess' }))
    const dialog = await screen.findByRole('dialog')
    await within(dialog).findByRole('button', { name: 'first.flow' })
    const search = within(dialog).getByLabelText('executions.catalogSearch', { selector: 'input' })
    fireEvent.change(search, { target: { value: 'old' } })
    fireEvent.click(within(dialog).getByRole('button', { name: 'search' }))
    await waitFor(() =>
      expect(listPublishedProcesses).toHaveBeenCalledWith(
        expect.objectContaining({ codePrefix: 'old' })
      )
    )
    fireEvent.change(search, { target: { value: 'current' } })
    fireEvent.click(within(dialog).getByRole('button', { name: 'search' }))
    await within(dialog).findByRole('button', { name: 'current.flow' })
    await act(async () => resolveOld({ codes: ['stale.flow'], nextCursor: null, hasMore: false }))
    expect(within(dialog).queryByRole('button', { name: 'stale.flow' })).not.toBeInTheDocument()
    expect(within(dialog).getByRole('button', { name: 'current.flow' })).toBeEnabled()
    expect(submit).not.toHaveBeenCalled()
  })

  it('keeps the target input stable when changing the selector and submits the new alias', async () => {
    renderForm()
    const target = screen.getByLabelText('durable.target')
    fireEvent.click(screen.getByRole('radio', { name: 'Alias' }))
    await waitFor(() =>
      expect(
        screen.queryByRole('button', { name: 'executions.chooseVersion' })
      ).not.toBeInTheDocument()
    )
    expect(screen.getByLabelText('durable.target')).toBe(target)
    fireEvent.change(target, { target: { value: 'production' } })
    fireEvent.click(screen.getByRole('button', { name: 'Submit' }))
    await waitFor(() =>
      expect(submit).toHaveBeenCalledWith({
        processCode: 'old.flow',
        selector: 'alias',
        target: 'production',
      })
    )
    fireEvent.click(screen.getByRole('radio', { name: 'durable.version' }))
    await waitFor(() =>
      expect(screen.getByRole('button', { name: 'executions.chooseVersion' })).toBeInTheDocument()
    )
    expect(screen.getByLabelText('durable.target')).toBe(target)
    expect(target).toHaveValue('')
  })

  it('does not reuse a Version as an Alias or carry a selected target to another flow', async () => {
    renderForm()
    fireEvent.click(screen.getByRole('radio', { name: 'Alias' }))
    expect(screen.getByLabelText('durable.target')).toHaveValue('')
    await waitFor(() =>
      expect(
        screen.queryByRole('button', { name: 'executions.chooseVersion' })
      ).not.toBeInTheDocument()
    )
    fireEvent.change(screen.getByLabelText('durable.target'), { target: { value: 'prod' } })
    fireEvent.change(screen.getByLabelText('durable.code'), { target: { value: 'other.flow' } })
    expect(screen.getByLabelText('durable.target')).toHaveValue('')
    expect(submit).not.toHaveBeenCalled()
  })

  it('reports a failed catalog read without inventing choices and can retry', async () => {
    vi.mocked(listPublishedProcesses)
      .mockRejectedValueOnce(new Error('unavailable'))
      .mockResolvedValueOnce({ codes: ['recovered.flow'], nextCursor: null, hasMore: false })
    renderForm()
    fireEvent.click(screen.getByRole('button', { name: 'executions.chooseProcess' }))
    const dialog = await screen.findByRole('dialog')
    await within(dialog).findByText('executions.catalogUnavailable')
    expect(screen.getByLabelText('durable.code')).toHaveValue('old.flow')
    fireEvent.click(within(dialog).getByRole('button', { name: 'common.retry' }))
    expect(await within(dialog).findByRole('button', { name: 'recovered.flow' })).toBeEnabled()
    expect(submit).not.toHaveBeenCalled()
  })
})
