import { fireEvent, render, screen, waitFor } from '@testing-library/react'
import { Link, MemoryRouter } from 'react-router-dom'
import { describe, expect, it, vi } from 'vitest'

import { SidebarProvider } from '@/shared/contexts/SidebarContext'
import { getSidebarDomain, isHubRootPath } from '@/shared/navigation/hubRoots'

import AppShell from '../AppShell'

vi.mock('../AppBar', () => ({ default: () => null }))
vi.mock('@/shared/components/MockBanner', () => ({ default: () => null }))

describe('AppShell sidebar layout', () => {
  it('removes the sidebar offset when entering the designer from operate', async () => {
    render(
      <MemoryRouter initialEntries={['/operate/processes']}>
        <SidebarProvider>
          <Link to="/build/designer">Open designer</Link>
          <Link to="/operate/processes">Open processes</Link>
          <Link to="/">Open home</Link>
          <Link to="/learn/examples">Open examples</Link>
          <AppShell
            loadExamples={() => Promise.resolve([])}
            loadProcesses={() => Promise.resolve([])}
          />
        </SidebarProvider>
      </MemoryRouter>
    )

    expect(screen.getByRole('main')).toHaveStyle({ marginLeft: '212px' })
    fireEvent.click(screen.getByRole('link', { name: 'Open designer' }))
    await waitFor(() => expect(screen.getByRole('main')).toHaveStyle({ marginLeft: '0px' }))
    fireEvent.click(screen.getByRole('link', { name: 'Open processes' }))
    await waitFor(() => expect(screen.getByRole('main')).toHaveStyle({ marginLeft: '212px' }))
    fireEvent.click(screen.getByRole('link', { name: 'Open home' }))
    expect(screen.getByRole('main')).toHaveStyle({ marginLeft: '0px' })
    fireEvent.click(screen.getByRole('link', { name: 'Open examples' }))
    expect(screen.getByRole('main')).toHaveStyle({ marginLeft: '212px' })
  })
})

describe('sidebar route ownership', () => {
  it('keeps the operate navigation stable from its overview through detail pages', () => {
    for (const path of ['/', '/learn', '/build', '/build/designer', '/settings']) {
      expect(getSidebarDomain(path)).toBeNull()
    }
    expect(isHubRootPath('/LEARN/')).toBe(true)
    expect(isHubRootPath('/build/')).toBe(true)
    expect(getSidebarDomain('/LEARN/')).toBeNull()
    expect(getSidebarDomain('/OPERATE/')).toBe('operate')
    expect(getSidebarDomain('/operate')).toBe('operate')
    expect(getSidebarDomain('/learn/examples')).toBe('learn')
    expect(getSidebarDomain('/operate/processes')).toBe('operate')
  })
})
