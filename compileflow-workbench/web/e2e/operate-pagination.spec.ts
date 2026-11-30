import { expect, test } from '@playwright/test'

import type { Deployment, ExecutionLog } from '../src/shared/contracts'

test('fixed Operate pagination stays usable after the fifty-row threshold', async ({ page }) => {
  const errors: string[] = []
  page.on('pageerror', (error) => errors.push(error.message))
  await page.goto('/operate/processes')

  // Exercise the production pagination controls with enough fixture records to
  // trigger Ant Design's automatic size chooser. Mock data is isolated to this page.
  await page.evaluate(async () => {
    const logsModule = '/src/operate/api/mockLogData.ts'
    const deploymentsModule = '/src/operate/api/mockDeploymentData.ts'
    const { mockLogs } = (await import(logsModule)) as { mockLogs: ExecutionLog[] }
    const { mockDeployments } = (await import(deploymentsModule)) as {
      mockDeployments: Deployment[]
    }
    const log = mockLogs[0]
    const deployment = mockDeployments[0]
    mockLogs.splice(
      0,
      mockLogs.length,
      ...Array.from({ length: 61 }, (_, index) => ({
        ...log,
        id: `pagination-log-${String(index).padStart(3, '0')}`,
        processCode: `pagination-flow-${index}`,
      }))
    )
    mockDeployments.splice(
      0,
      mockDeployments.length,
      ...Array.from({ length: 61 }, (_, index) => ({
        ...deployment,
        id: `pagination-deployment-${String(index).padStart(3, '0')}`,
      }))
    )
  })

  await page.locator('a[href="/operate/logs"]').first().click()
  await expect(page.getByRole('cell', { name: 'pagination-flow-0', exact: true })).toBeVisible()
  await expect(page.locator('.ant-pagination-options-size-changer')).toHaveCount(0)
  await expect(page.locator('.ant-table-tbody > tr[data-row-key]')).toHaveCount(20)
  await page.locator('.ant-pagination-item[title="2"]').click()
  await expect(page.getByRole('cell', { name: 'pagination-flow-20', exact: true })).toBeVisible()
  await expect(page.getByRole('cell', { name: 'pagination-flow-0', exact: true })).toHaveCount(0)
  await expect(page.locator('.ant-table-tbody > tr[data-row-key]')).toHaveCount(20)
  await page.screenshot({ path: test.info().outputPath('logs-page-two.png'), fullPage: true })

  await page.locator('a[href="/operate/deployments"]').first().click()
  await expect(page.getByText('pagination-deployment-000', { exact: true })).toBeVisible()
  await expect(page.locator('.ant-pagination-options-size-changer')).toHaveCount(0)
  await expect(page.locator('.ant-table-tbody > tr[data-row-key]')).toHaveCount(10)
  await page.locator('.ant-pagination-item[title="2"]').click()
  await expect(page.getByText('pagination-deployment-010', { exact: true })).toBeVisible()
  await expect(page.getByText('pagination-deployment-000', { exact: true })).toHaveCount(0)
  await expect(page.locator('.ant-table-tbody > tr[data-row-key]')).toHaveCount(10)
  await page.screenshot({
    path: test.info().outputPath('deployments-page-two.png'),
    fullPage: true,
  })
  expect(errors).toEqual([])
})
