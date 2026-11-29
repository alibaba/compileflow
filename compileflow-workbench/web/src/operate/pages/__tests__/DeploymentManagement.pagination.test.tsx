import { act, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { App } from 'antd'
import { MemoryRouter, useLocation } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { getDeployments } from '@/operate/api/deployments'
import { mockDeployments } from '@/operate/api/mockDeploymentData'
import DeploymentManagement from '@/operate/pages/DeploymentManagement'
import i18n from '@/shared/i18n'

vi.mock('@/operate/api/deployments', () => ({
  getDeployments: vi.fn(),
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

  it.each(['11', '2147483647'])(
    'limits deep-link page %s to already loaded records without scanning cursor history',
    async (page) => {
      let completeFirst!: (value: typeof firstPage) => void
      vi.mocked(getDeployments)
        .mockReturnValueOnce(
          new Promise((resolve) => {
            completeFirst = resolve
          })
        )
        .mockImplementation(() => new Promise(() => undefined))
      renderPage(page)

      await act(async () => completeFirst(firstPage))

      expect(getDeployments).toHaveBeenCalledOnce()
      expect(screen.getByTestId('location')).toHaveTextContent('page=10')
      expect(screen.getByText('deployment-90')).toBeVisible()
      expect(loadMoreButton()).toBeEnabled()
    }
  )

  it('loads a further cursor page only on demand and keeps failures recoverable', async () => {
    vi.mocked(getDeployments)
      .mockResolvedValueOnce(firstPage)
      .mockRejectedValueOnce(new Error('network unavailable'))
    renderPage()
    await waitFor(() => expect(loadMoreButton()).toBeEnabled())
    expect(getDeployments).toHaveBeenCalledOnce()

    fireEvent.click(loadMoreButton())

    await screen.findByRole('button', { name: /重\s*试/ })
    expect(getDeployments).toHaveBeenCalledTimes(2)
    expect(vi.mocked(getDeployments).mock.calls[1][0]?.cursor).toBe('cursor-100')
    vi.mocked(getDeployments)
      .mockResolvedValueOnce(firstPage)
      .mockResolvedValueOnce({
        deployments: [{ ...mockDeployments[0], id: 'last' }],
        nextCursor: null,
        hasMore: false,
      })

    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }))
    })

    expect(vi.mocked(getDeployments).mock.calls.map(([params]) => params?.cursor)).toEqual([
      undefined,
      'cursor-100',
      undefined,
    ])
    expect(loadMoreButton()).toBeEnabled()
    expect(screen.queryByRole('button', { name: /重\s*试/ })).not.toBeInTheDocument()

    fireEvent.click(loadMoreButton())

    await waitFor(() => {
      expect(getDeployments).toHaveBeenCalledTimes(4)
      expect(
        screen.queryByRole('button', { name: (name) => name.includes(i18n.t('common.loadMore')) })
      ).not.toBeInTheDocument()
    })
  })
})
