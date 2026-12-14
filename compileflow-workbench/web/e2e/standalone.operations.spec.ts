import { expect, test, type Page } from '@playwright/test'

import { threshold } from '../src/operate/comparison/__tests__/threshold'

import { assertNoPageErrors, trackErrors } from './journey-helpers'

const overview = '/workbench/#/operate'

async function inSandbox(page: Page, exercise: () => Promise<void>) {
  const calls: string[] = []
  const errors = trackErrors(page)
  page.on('request', (request) => {
    const { pathname } = new URL(request.url())
    if (
      /^\/(?:workbench\/)?(?:api|health|actuator)(?:\/|$)/.test(pathname) ||
      request.method() !== 'GET'
    )
      calls.push(request.url())
  })
  await exercise()
  expect(calls).toEqual([])
  await assertNoPageErrors(errors)
}

test('AI approval resumes the same run and reset restores the original wait', async ({ page }) => {
  await inSandbox(page, async () => {
    await page.goto('/workbench/')
    await page.getByRole('link', { name: '体验运维' }).click()
    const scenario = page.getByRole('link', { name: /AI 研究简报/ })
    const approve = page.getByRole('button', { name: /模拟回调/ })
    await scenario.click()
    await expect(page.getByText('research.approved').first()).toBeVisible()
    await approve.click()
    await expect(page.getByRole('main')).toContainText('BRIEF-000001')
    await expect(approve).toHaveCount(0)
    await page.getByRole('link', { name: '运行概览' }).click()
    await scenario.click()
    await expect(page.getByRole('main')).toContainText('agent-research-tbbpm')
    await expect(approve).toHaveCount(0)
    await page.getByRole('button', { name: /重置演示/ }).click()
    await page
      .locator('.ant-popconfirm')
      .getByRole('button', { name: /重置演示/ })
      .click()
    await expect(page).toHaveURL(/#\/operate$/)
    await scenario.click()
    await expect(approve).toBeEnabled()
  })
})

test('sandbox reviews a local change report offline and discards it on close', async ({ page }) => {
  await inSandbox(page, async () => {
    await page.goto(overview + '/processes')
    const open = page.getByRole('button', { name: /变更审查$/ })
    const dialog = page.getByRole('dialog', { name: '变更审查' })
    const choose = dialog.getByRole('button', { name: /选择对比报告/ })
    await open.click()
    await expect(choose).toBeVisible()

    const requests: string[] = []
    page.on('request', (request) => requests.push(request.url()))
    const report = { ...threshold(), code: 'local.quote.review' }
    const [file] = await Promise.all([page.waitForEvent('filechooser'), choose.click()])
    await file.setFiles({
      name: 'review.json',
      mimeType: 'application/json',
      buffer: Buffer.from(JSON.stringify(report)),
    })
    await expect(dialog.getByRole('heading', { name: report.code })).toBeVisible()
    await expect(dialog.getByText('本次检查未通过', { exact: true })).toBeVisible()
    await page.keyboard.press('Escape')
    await expect(dialog).toBeHidden()
    await open.click()
    await expect(choose).toBeVisible()
    await expect(dialog).not.toContainText(report.code)
    expect(requests).toEqual([])
  })
})

test('canary analysis and traffic changes are shared with the release overview', async ({
  page,
}) => {
  await inSandbox(page, async () => {
    await page.goto(overview)
    await page.getByRole('link', { name: /支付流程灰度/ }).click()
    await page.getByRole('button', { name: /健康评估/ }).click()
    await expect(page.getByText('灰度版本健康', { exact: true })).toBeVisible()
    const weight = page.getByRole('slider', { name: '灰度流量权重' })
    await weight.press('ArrowRight')
    const newWeight = Number(await weight.getAttribute('aria-valuenow'))
    expect(newWeight).toBeGreaterThan(2000)
    await page.getByRole('button', { name: '调整权重' }).click()
    await expect(page.getByRole('main').getByText('灰度权重已更新')).toBeVisible()
    await page.getByRole('link', { name: '运行概览' }).click()
    await expect(page.getByRole('main')).toContainText('灰度 ' + newWeight / 100 + '%')
  })
})

test('a timed-out invocation can be retried and traced to both log entries', async ({ page }) => {
  await inSandbox(page, async () => {
    await page.goto(overview)
    await page.getByRole('link', { name: /订单审批超时重试/ }).click()
    await page.getByRole('checkbox', { name: /模拟首次执行超时/ }).check()
    await page.getByRole('button', { name: '执行已发布流程' }).click()
    await expect(page.getByRole('main')).toContainText('死信')
    const id = new URLSearchParams(new URL(page.url()).hash.split('?')[1]).get('invocationId')
    expect(id).toBeTruthy()
    await page.getByRole('link', { name: '打开调用账本' }).click()
    await page.getByRole('button', { name: '重新入队', exact: true }).click()
    await page
      .getByRole('dialog', { name: /是否重新入队/ })
      .getByRole('button', { name: /确\s*认/ })
      .click()
    const drawer = page
      .getByRole('dialog')
      .filter({ has: page.getByRole('link', { name: '日志', exact: true }) })
    await expect(drawer).toContainText('成功')
    await drawer.getByRole('link', { name: '日志', exact: true }).click()
    await expect(page).toHaveURL(new RegExp('invocationId=' + id))
    await expect(page.locator('main tbody tr[data-row-key]')).toHaveCount(2)
  })
})

test('draft opened from Operate loads into the designer without a Server', async ({ page }) => {
  await inSandbox(page, async () => {
    await page.goto(overview + '/processes')
    const row = page.getByRole('row').filter({ hasText: 'order-approval-bpmn' })
    await row.getByRole('button', { name: /编\s*辑/ }).click()
    await expect(page).toHaveURL(/source=operateProcessCode/)
    await expect(page.locator('.x6-node').first()).toBeVisible()
    await expect(page.getByRole('main')).toContainText('订单审批')
  })
})

test('mobile navigation opens the sandbox and its main views in dark mode', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await page.addInitScript(() => localStorage.setItem('compileflow:theme', 'dark'))
  await inSandbox(page, async () => {
    await page.goto(overview)
    for (const path of [
      '',
      '/executions',
      '/durable-runs',
      '/processes',
      '/deployments',
      '/deploy-wizard',
      '/monitoring',
      '/logs',
    ]) {
      if (path) await page.goto(overview + path)
      await expect(page.getByRole('heading', { level: 1 })).toBeVisible()
      await expect(page.getByRole('complementary', { name: '运维沙盒' })).toBeVisible()
      expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(
        390
      )
      const title = page.getByRole('heading', { level: 1 })
      expect(await title.evaluate((h) => h.closest('header')?.clientHeight ?? 0)).toBeLessThan(285)
    }
  })
})

test('a new published snapshot can be deployed and invoked through its alias', async ({ page }) => {
  await inSandbox(page, async () => {
    await page.goto(overview + '/processes')
    await page.getByRole('button', { name: '发布记录 · product-launch-bpmn' }).click()
    const history = page.getByRole('dialog', { name: /发布记录/ })
    await history.getByRole('button', { name: '发布当前草稿' }).click()
    await expect(history.getByText(/已发布的流程定义/)).toBeVisible()
    await history.getByRole('button', { name: /部\s*署/ }).click()
    await expect(page).toHaveURL(/deploy-wizard\?.*version=/)
    const version = new URLSearchParams(new URL(page.url()).hash.split('?')[1]).get('version')
    expect(version).toBeTruthy()
    await page.getByRole('button', { name: '下一步' }).click()
    await page.getByRole('combobox', { name: /别名/ }).click()
    await page
      .locator('.ant-select-dropdown:visible .ant-select-item-option')
      .filter({ hasText: /开发别名|DEV/ })
      .first()
      .click()
    await page.getByRole('button', { name: '下一步' }).click()
    await page
      .locator('main')
      .getByRole('button', { name: /^(rocket\s*)?(立即部署|部署)$/ })
      .click()
    await page.getByRole('button', { name: /查看部署/ }).click()
    await page.getByRole('button', { name: /按别名执行/ }).click()
    await expect(page).toHaveURL(/executions\?.*alias=/)
    await page.getByRole('button', { name: '执行已发布流程' }).click()
    await expect(page.getByRole('main')).toContainText('已记录本次模拟执行')
    await expect(page.getByRole('main')).toContainText(version!)
  })
})
