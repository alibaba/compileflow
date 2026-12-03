import { act, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { App } from 'antd'
import { createMemoryRouter, Outlet, RouterProvider } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { listMockProcesses } from '@/shared/api/mockProcessData'
import { deleteProcess, listProcesses } from '@/shared/api/processes'
import i18n from '@/shared/i18n'
import { renderWithAntd } from '@/test/renderWithAntd'

import ProcessManagement from '../ProcessManagement'

vi.mock('@/shared/api/processes', () => ({
  createProcess: vi.fn(),
  deleteProcess: vi.fn(),
  duplicateProcess: vi.fn(),
  listProcesses: vi.fn(),
  importProcessXml: vi.fn(),
  publishProcess: vi.fn(),
}))

describe('process deletion confirmation ownership', () => {
  beforeEach(async () => {
    vi.resetAllMocks()
    await i18n.changeLanguage('en')
  })

  it('recovers the last valid page after deleting the only row on the final page', async () => {
    const source = listMockProcesses().data[0]
    const retained = Array.from({ length: 10 }, (_, index) => ({
      ...source,
      code: `retained-${index}`,
      name: `Retained ${index}`,
    }))
    let deleted = false
    let resolveRetainedPage!: () => void
    const retainedPage = new Promise<void>((resolve) => {
      resolveRetainedPage = resolve
    })
    vi.mocked(listProcesses).mockImplementation(async (params) => {
      const page = params?.page ?? 1
      if (deleted && page === 1) await retainedPage
      return {
        data: page === 2 ? (deleted ? [] : [source]) : retained,
        total: deleted ? 10 : 11,
        page,
        pageSize: 10,
      }
    })
    vi.mocked(deleteProcess).mockImplementation(async () => {
      deleted = true
    })
    const router = createMemoryRouter([{ path: '/processes', element: <ProcessManagement /> }], {
      initialEntries: ['/processes?page=2&keyword=order'],
    })
    const user = userEvent.setup()
    renderWithAntd(
      <App>
        <RouterProvider router={router} />
      </App>
    )
    await user.click(
      await screen.findByRole('button', { name: `${i18n.t('common.more')}: ${source.name}` })
    )
    await user.click(await screen.findByRole('menuitem', { name: /Delete$/ }))
    await user.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Yes' }))

    await waitFor(() => expect(screen.queryByText(source.code)).not.toBeInTheDocument())
    await waitFor(() =>
      expect(listProcesses).toHaveBeenLastCalledWith(
        expect.objectContaining({ page: 1, keyword: 'order' })
      )
    )
    expect(screen.queryByText(retained[0].code)).not.toBeInTheDocument()
    await act(async () => resolveRetainedPage())
    expect(await screen.findByText(retained[0].code)).toBeInTheDocument()
    expect(screen.getByTitle('1')).toHaveClass('ant-pagination-item-active')
    await waitFor(() =>
      expect(new URLSearchParams(router.state.location.search).get('page')).toBeNull()
    )
    expect(new URLSearchParams(router.state.location.search).get('keyword')).toBe('order')
    expect(listProcesses).toHaveBeenLastCalledWith(
      expect.objectContaining({ page: 1, keyword: 'order' })
    )
  })

  it('closes its confirmation when browser history leaves the process page', async () => {
    const source = listMockProcesses().data[0]
    vi.mocked(listProcesses).mockResolvedValue({
      data: [source],
      total: 1,
      page: 1,
      pageSize: 10,
    })
    const router = createMemoryRouter(
      [
        {
          element: (
            <App>
              <Outlet />
            </App>
          ),
          children: [
            { path: '/other', element: <div>Other route</div> },
            { path: '/processes', element: <ProcessManagement /> },
          ],
        },
      ],
      { initialEntries: ['/other', '/processes'], initialIndex: 1 }
    )
    const user = userEvent.setup()
    renderWithAntd(<RouterProvider router={router} />)
    await user.click(
      await screen.findByRole('button', { name: `${i18n.t('common.more')}: ${source.name}` })
    )
    await user.click(await screen.findByRole('menuitem', { name: /Delete$/ }))
    const dialog = await screen.findByRole('dialog')
    expect(dialog).toHaveTextContent(i18n.t('process.deleteConfirm'))

    await act(() => router.navigate(-1))
    await screen.findByText('Other route')

    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
    expect(deleteProcess).not.toHaveBeenCalled()
  })
})
