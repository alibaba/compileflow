import { fireEvent, render, screen, waitFor } from '@testing-library/react'
import { Link, MemoryRouter } from 'react-router-dom'
import { describe, expect, it, vi } from 'vitest'

import { SidebarProvider } from '@/shared/contexts/SidebarContext'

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
  })
})
