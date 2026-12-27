import { fireEvent, render, screen, waitFor } from '@testing-library/react'
import { App, ConfigProvider } from 'antd'
import { MemoryRouter } from 'react-router-dom'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { exportLogs, listLogs } from '@/operate/api/logs'
import Logs from '@/operate/pages/Logs'
import { getExecutionCapabilities } from '@/shared/api/execution'
vi.mock('@/shared/api/execution', () => ({ getExecutionCapabilities: vi.fn() }))
vi.mock('@/operate/api/logs', () => ({
  listLogs: vi.fn(),
  getLogById: vi.fn(),
  exportLogs: vi.fn(),
  purgeLogs: vi.fn(),
}))
describe('date-only log range', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    vi.mocked(getExecutionCapabilities).mockResolvedValue({
      target: 'PROCESS',
      environment: 'PRODUCTION',
      admissionEnabled: true,
      previewEnabled: false,
      resultsEnabled: false,
      operatorEnabled: false,
      routeCompletion: 'LOCAL_EXECUTABLE',
    })
  })
  afterEach(() => {
    vi.restoreAllMocks()
  })
  it.each([
    { date: '2026-02-10', month: 1, day: 10 },
    { date: '2026-03-08', month: 2, day: 8 },
    { date: '2026-11-01', month: 10, day: 1 },
  ])('includes the whole selected $date in both list and export', async ({ date, month, day }) => {
    vi.mocked(listLogs).mockResolvedValue({ data: [], total: 0, page: 1, pageSize: 20 })
    render(
      <MemoryRouter>
        <ConfigProvider theme={{ token: { motion: false } }}>
          <App>
            <Logs />
          </App>
        </ConfigProvider>
      </MemoryRouter>
    )
    await waitFor(() => expect(listLogs).toHaveBeenCalled())
    const start = screen.getByPlaceholderText('开始日期')
    const end = screen.getByPlaceholderText('结束日期')
    fireEvent.focus(start)
    fireEvent.change(start, { target: { value: date } })
    fireEvent.keyDown(start, { key: 'Enter', keyCode: 13 })
    fireEvent.focus(end)
    fireEvent.change(end, { target: { value: date } })
    fireEvent.keyDown(end, { key: 'Enter', keyCode: 13 })
    fireEvent.blur(end)
    await waitFor(() => expect(vi.mocked(listLogs).mock.lastCall?.[0]?.startTime).toBeDefined())
    const query = vi.mocked(listLogs).mock.lastCall?.[0]
    expect(new Date(query!.startTime!)).toEqual(new Date(2026, month, day, 0, 0, 0, 0))
    expect(new Date(query!.endTime!)).toEqual(new Date(2026, month, day, 23, 59, 59, 999))
    if (Intl.DateTimeFormat().resolvedOptions().timeZone === 'America/New_York') {
      expect(Date.parse(query!.endTime!) - Date.parse(query!.startTime!) + 1).toBe(
        (month === 2 ? 23 : month === 10 ? 25 : 24) * 60 * 60 * 1000
      )
    }
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})
    vi.mocked(exportLogs).mockResolvedValue(new Blob(['csv']))
    fireEvent.click(screen.getByRole('button', { name: /导出/ }))
    await waitFor(() =>
      expect(exportLogs).toHaveBeenCalledWith(
        expect.objectContaining({ startTime: query!.startTime, endTime: query!.endTime })
      )
    )
  })
})
