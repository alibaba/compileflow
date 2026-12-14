import { act, fireEvent, render, screen, within } from '@testing-library/react'
import { createMemoryRouter, MemoryRouter, RouterProvider } from 'react-router-dom'
import { afterEach, describe, expect, it, vi } from 'vitest'

import * as config from '@/shared/config/buildConfig'
import { LanguageProvider } from '@/shared/contexts/LanguageContext'
import { useMediaQuery } from '@/shared/hooks/useMediaQuery'
import { LANGUAGE_STORAGE_KEY } from '@/shared/i18n'
import { SiteWorkspaceRedirect } from '@/shared/navigation/SiteWorkspaceRedirect'

import AppBar from '../AppBar'

vi.mock('@/shared/hooks/useMediaQuery', () => ({ useMediaQuery: vi.fn() }))
vi.mock('@/shared/contexts/ThemeContext', () => ({
  useTheme: () => ({ theme: 'light', setTheme: vi.fn() }),
}))
vi.mock('@/shared/components/ThemeToggle', () => ({ default: () => null }))

function mountBar(mobile = false) {
  vi.spyOn(config, 'isStandaloneMode').mockReturnValue(true)
  vi.mocked(useMediaQuery).mockReturnValue(mobile)
  render(
    <MemoryRouter initialEntries={['/learn/examples']}>
      <LanguageProvider>
        <AppBar loadExamples={async () => []} loadProcesses={async () => []} />
      </LanguageProvider>
    </MemoryRouter>
  )
}

describe('Website Workbench navigation', () => {
  afterEach(() => {
    vi.restoreAllMocks()
    delete document.documentElement.dataset.compileflowSite
  })

  it('replaces the old home entry without losing its route query or fragment', async () => {
    const router = createMemoryRouter(
      [
        { path: '/', element: <SiteWorkspaceRedirect /> },
        { path: '/build', element: <span>Workspace</span> },
      ],
      { initialEntries: ['/?from=docs#recent'] }
    )
    render(<RouterProvider router={router} />)
    expect(await screen.findByText('Workspace')).toBeVisible()
    expect(router.state.historyAction).toBe('REPLACE')
    expect(router.state.location).toMatchObject({
      pathname: '/build',
      search: '?from=docs',
      hash: '#recent',
    })
  })

  it('links the logo to the workspace and keeps the product site out of app navigation', async () => {
    document.documentElement.dataset.compileflowSite = 'true'
    mountBar()
    const logo = screen.getByRole('link', { name: '返回工作区' })
    expect(logo).toHaveAttribute('href', '/build')
    expect(screen.queryByRole('link', { name: '首页' })).not.toBeInTheDocument()
    const site = screen.getByRole('link', { name: '官网' })
    expect(site).toHaveAttribute('href', '/zh/')
    expect(site).toHaveAttribute('target', '_blank')
    act(() => {
      window.dispatchEvent(
        new StorageEvent('storage', { key: LANGUAGE_STORAGE_KEY, newValue: 'en' })
      )
    })
    expect(await screen.findByRole('link', { name: 'Website' })).toHaveAttribute('href', '/')
    fireEvent.click(logo)
    expect(screen.queryByRole('navigation', { name: 'Breadcrumb' })).not.toBeInTheDocument()
  })

  it('offers the same website link in the mobile drawer', async () => {
    document.documentElement.dataset.compileflowSite = 'true'
    mountBar(true)
    fireEvent.click(screen.getByRole('button', { name: '打开导航菜单' }))
    const drawer = within(await screen.findByRole('dialog'))
    expect(drawer.getByRole('link', { name: '官网' })).toHaveAttribute('href', '/zh/')
    expect(drawer.queryByRole('link', { name: '首页' })).not.toBeInTheDocument()
  })

  it('preserves the product home for self-hosted standalone installations', () => {
    mountBar()
    expect(screen.getByRole('link', { name: '返回首页' })).toHaveAttribute('href', '/')
    expect(screen.getAllByRole('link', { name: '首页' })).toHaveLength(2)
    expect(screen.queryByRole('link', { name: '官网' })).not.toBeInTheDocument()
  })
})
