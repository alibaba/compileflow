import { expect, test } from '@playwright/test'

import type { MonitoringMetrics } from '../../src/shared/contracts'

for (const outcome of ['success', 'failure'] as const) {
  test(`monitoring range change hides earlier observations during ${outcome}`, async ({ page }) => {
    const errors: string[] = []
    page.on('pageerror', (error) => errors.push(error.message))
    await page.addInitScript(() => localStorage.setItem('compileflow:language', 'en'))
    let release!: () => void
    const pending = new Promise<void>((resolve) => {
      release = resolve
    })
    let nextWindowRequested = false
    // Only delay/fail the HTTP observation. The real page, hook and API client remain in use.
    await page.route(
      (url) => url.pathname === '/api/monitoring/metrics',
      async (route) => {
        const range = new URL(route.request().url()).searchParams.get('timeRange')
        const next = range === '7d'
        if (next) {
          nextWindowRequested = true
          await pending
        }
        if (next && outcome === 'failure') {
          await route.fulfill({
            status: 503,
            contentType: 'application/problem+json',
            json: { title: 'Metrics unavailable', status: 503, code: 'METRICS_UNAVAILABLE' },
          })
          return
        }
        const metrics: MonitoringMetrics = {
          scope: 'workbench_server',
          totalExecutions: next ? 70007 : 24024,
          successExecutions: next ? 70007 : 24024,
          failedExecutions: 0,
          averageDurationMs: 1,
          processesWithAliases: 1,
          timeRange: next ? '7d' : '24h',
          windowStart: next ? '2026-11-24T00:00:00Z' : '2026-11-30T00:00:00Z',
          windowEnd: '2026-12-01T00:00:00Z',
          timestamp: '2026-12-01T00:00:00Z',
        }
        await route.fulfill({ json: metrics })
      }
    )
    await page.goto('/operate/monitoring?timeRange=24h')
    const metric = page.locator('[class*="metricCard"]').filter({
      has: page.getByText('Executions', { exact: true }),
    })
    await expect(metric).toContainText('24024')
    await page.getByRole('combobox', { name: 'Time range', exact: true }).click()
    try {
      await page.locator('.ant-select-item-option-content').getByText('7d', { exact: true }).click()
      await expect.poll(() => nextWindowRequested).toBe(true)
      await expect(metric).not.toContainText('24024')
      await expect(page.locator('main .ant-spin-spinning').first()).toBeVisible()
      await page.screenshot({ path: test.info().outputPath('range-loading.png'), fullPage: true })
    } finally {
      release()
    }
    if (outcome === 'success') {
      await expect(metric).toContainText('70007')
    } else {
      await expect(
        page.getByText('Some monitoring sources could not be refreshed', { exact: true })
      ).toBeVisible()
      await expect(metric).toContainText('-')
    }
    await expect(metric).not.toContainText('24024')
    await page.screenshot({ path: test.info().outputPath(`range-${outcome}.png`), fullPage: true })
    expect(errors).toEqual([])
  })
}
