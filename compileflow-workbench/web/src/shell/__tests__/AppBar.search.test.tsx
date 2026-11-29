import { fireEvent, render, screen, waitFor } from '@testing-library/react'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it, vi } from 'vitest'

import AppBar from '@/shell/AppBar'
const media = vi.hoisted(() => ({ mobile: true }))
vi.mock('@/shared/hooks/useMediaQuery', () => ({ useMediaQuery: () => media.mobile }))
vi.mock('@/shared/contexts/LanguageContext', () => ({
  useLanguage: () => ({ language: 'zh', setLanguage: vi.fn() }),
}))
vi.mock('@/shared/contexts/ThemeContext', () => ({
  useTheme: () => ({ theme: 'light', setTheme: vi.fn() }),
}))
vi.mock('@/shared/components/ThemeToggle', () => ({ default: () => null }))
vi.mock('@/shell/components/Breadcrumb', () => ({ default: () => null }))
describe('review global search shortcut', () => {
  it('keeps one search owner when a used mobile drawer becomes desktop', async () => {
    const loadExamples = vi.fn().mockResolvedValue([])
    const loadProcesses = vi.fn().mockResolvedValue([])
    const content = () => (
      <MemoryRouter>
        <AppBar loadExamples={loadExamples} loadProcesses={loadProcesses} />
      </MemoryRouter>
    )
    const view = render(content())
    fireEvent.click(screen.getByRole('button', { name: '打开导航菜单' }))
    await screen.findByRole('dialog')
    media.mobile = false
    view.rerender(content())
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
    fireEvent.keyDown(window, { key: 'k', ctrlKey: true })
    await waitFor(() => expect(screen.getAllByRole('dialog')).toHaveLength(1))
    expect(loadExamples).toHaveBeenCalledTimes(1)
    expect(loadProcesses).toHaveBeenCalledTimes(1)
  })
})
