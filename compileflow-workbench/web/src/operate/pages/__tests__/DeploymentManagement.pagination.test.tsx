import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { App } from 'antd'
import { MemoryRouter, useLocation } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { listDeployments } from '@/operate/api/deployments'
import { mockDeployments } from '@/operate/api/mockDeploymentData'
import DeploymentManagement from '@/operate/pages/DeploymentManagement'
import i18n from '@/shared/i18n'

vi.mock('@/operate/api/deployments', () => ({
  listDeployments: vi.fn(),
  getDeploymentRoute: vi.fn(),
  abortCanary: vi.fn(),
  rollbackDeployment: vi.fn(),
}))

const firstPage = {
  deployments: Array.from({ length: 100 }, (_, index) => ({
    ...mockDeployments[0],
    id: `deployment-${index}`,
  })),
  nextCursor: 'cursor-100',
  hasMore: true,
}

function renderPage(page = '1') {
  function LocationProbe() {
    return <output data-testid="location">{useLocation().search}</output>
  }
  return render(
    <MemoryRouter initialEntries={[`/operate/deployments?page=${page}`]}>
      <App>
        <DeploymentManagement />
        <LocationProbe />
      </App>
    </MemoryRouter>
  )
}

const loadMoreButton = () =>
  screen.getByRole('button', { name: (name) => name.includes(i18n.t('common.loadMore')) })

describe('bounded deployment browsing', () => {
  beforeEach(() => vi.resetAllMocks())

  it('keeps fixed ten-row pages when more than fifty deployments are loaded', async () => {
    vi.mocked(listDeployments).mockResolvedValue(firstPage)
    const { container } = renderPage()
    await screen.findByText('deployment-0')

    expect(container.querySelector('.ant-pagination-options-size-changer')).toBeNull()
    fireEvent.click(within(screen.getByTitle('2')).getByRole('button'))
    await screen.findByText('deployment-10')
    expect(screen.queryByText('deployment-0')).not.toBeInTheDocument()
    expect(listDeployments).toHaveBeenCalledOnce()
  })

  it.each(['11', '2147483647'])(
    'limits deep-link page %s to already loaded records without scanning cursor history',
    async (page) => {
      let completeFirst!: (value: typeof firstPage) => void
      vi.mocked(listDeployments)
        .mockReturnValueOnce(
          new Promise((resolve) => {
            completeFirst = resolve
          })
        )
        .mockImplementation(() => new Promise(() => undefined))
      renderPage(page)

      await act(async () => completeFirst(firstPage))

      expect(listDeployments).toHaveBeenCalledOnce()
      expect(screen.getByTestId('location')).toHaveTextContent('page=10')
      expect(screen.getByText('deployment-90')).toBeVisible()
      expect(loadMoreButton()).toBeEnabled()
    }
  )

  it('loads a further cursor page only on demand and keeps failures recoverable', async () => {
    vi.mocked(listDeployments)
      .mockResolvedValueOnce(firstPage)
      .mockRejectedValueOnce(new Error('network unavailable'))
    renderPage()
    await waitFor(() => expect(loadMoreButton()).toBeEnabled())
    expect(listDeployments).toHaveBeenCalledOnce()

    fireEvent.click(loadMoreButton())

    await screen.findByRole('button', { name: /重\s*试/ })
    expect(listDeployments).toHaveBeenCalledTimes(2)
    expect(vi.mocked(listDeployments).mock.calls[1][0]?.cursor).toBe('cursor-100')
    const lastPage = {
      deployments: [{ ...mockDeployments[0], id: 'last' }],
      nextCursor: null,
      hasMore: false,
    }
    let completeLast!: (value: typeof lastPage) => void
    vi.mocked(listDeployments)
      .mockResolvedValueOnce(firstPage)
      .mockReturnValueOnce(
        new Promise((resolve) => {
          completeLast = resolve
        })
      )

    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }))
    })

    expect(vi.mocked(listDeployments).mock.calls.map(([params]) => params?.cursor)).toEqual([
      undefined,
      'cursor-100',
      undefined,
    ])
    expect(loadMoreButton()).toBeEnabled()
    expect(screen.queryByRole('button', { name: /重\s*试/ })).not.toBeInTheDocument()

    await act(async () => {
      fireEvent.click(loadMoreButton())
    })

    expect(listDeployments).toHaveBeenCalledTimes(4)
    expect(vi.mocked(listDeployments).mock.calls[3][0]).toEqual({
      cursor: 'cursor-100',
      limit: 100,
    })
    expect(loadMoreButton()).toHaveClass('ant-btn-loading')

    await act(async () => completeLast(lastPage))

    await waitFor(() => {
      expect(listDeployments).toHaveBeenCalledTimes(4)
      expect(
        screen.queryByRole('button', { name: (name) => name.includes(i18n.t('common.loadMore')) })
      ).not.toBeInTheDocument()
    })
  })
})
