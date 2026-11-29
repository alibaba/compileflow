import { fireEvent, render, screen } from '@testing-library/react'
import { App } from 'antd'
import { MemoryRouter, Route, Routes } from 'react-router-dom'
import { describe, expect, it, vi } from 'vitest'

import { useDeploymentDetailData } from '@/operate/hooks/useDeploymentDetailData'
import DeploymentDetail from '@/operate/pages/DeploymentDetail'

vi.mock('@/operate/hooks/useDeploymentDetailData', () => ({
  useDeploymentDetailData: vi.fn(),
}))
vi.mock('@/shared/hooks/useExecutionCapabilities', () => ({
  useExecutionCapabilities: () => ({ capabilities: null }),
}))
vi.mock('@/shared/hooks/usePageTitle', () => ({ usePageTitle: vi.fn() }))
vi.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}))

function Page() {
  return (
    <App>
      <MemoryRouter initialEntries={['/deployments/rollout-1']}>
        <Routes>
          <Route path="/deployments/:id" element={<DeploymentDetail />} />
        </Routes>
      </MemoryRouter>
    </App>
  )
}

describe('deployment event history', () => {
  it('offers explicit continuation, locks a pending click, and removes the final-page button', () => {
    const loadMoreEvents = vi.fn(async () => {})
    const detail: ReturnType<typeof useDeploymentDetailData> = {
      action: undefined,
      canaryValue: 1_000,
      canRetireAlias: false,
      deployment: {
        id: 'rollout-1',
        processCode: 'events',
        version: 'v1',
        alias: 'production',
        operation: 'deploy',
        status: 'completed',
        strategy: 'all_at_once',
        revision: '1',
        baseRouteRevision: '0',
        routeRevision: '1',
        createdAt: '2026-08-02T00:00:00Z',
        createdBy: 'operator',
      },
      evaluateHealth: vi.fn(async () => {}),
      events: [
        {
          id: '9223372036854775807',
          sequence: '9007199254740993',
          type: 'COMPLETED',
          fromPhase: null,
          toPhase: 'completed',
          targetWeightBps: 10_000,
          actor: 'operator',
          reason: null,
          timestamp: '2026-08-02T00:00:00Z',
        },
      ],
      hasMoreEvents: true,
      health: undefined,
      loadMoreEvents,
      loadingMoreEvents: false,
      loadError: false,
      loading: false,
      promote: vi.fn(async () => undefined),
      restoreBaseline: vi.fn(async () => undefined),
      retireAlias: vi.fn(async () => undefined),
      reload: vi.fn(async () => {}),
      route: undefined,
      setCanaryValue: vi.fn(),
      updateCanary: vi.fn(async () => {}),
    }
    vi.mocked(useDeploymentDetailData).mockReturnValue(detail)
    const view = render(<Page />)

    fireEvent.click(screen.getByRole('button', { name: /common\.loadMore/ }))
    expect(loadMoreEvents).toHaveBeenCalledOnce()

    vi.mocked(useDeploymentDetailData).mockReturnValue({ ...detail, loadingMoreEvents: true })
    view.rerender(<Page />)
    expect(screen.getByRole('button', { name: /common\.loadMore/ })).toBeDisabled()

    vi.mocked(useDeploymentDetailData).mockReturnValue({ ...detail, hasMoreEvents: false })
    view.rerender(<Page />)
    expect(screen.queryByRole('button', { name: /common\.loadMore/ })).not.toBeInTheDocument()
  })
})
