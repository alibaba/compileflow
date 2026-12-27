import { expect, test } from '@playwright/test'

import { browserUrl } from './support/integrationRuntime'

test('Process preview reservation survives Learn-to-Build navigation and debug mode changes', async ({
  page,
}) => {
  test.skip(!browserUrl, 'Browser integration is required')
  test.setTimeout(40_000)
  page.setDefaultTimeout(10_000)
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.addInitScript(() => localStorage.setItem('compileflow:language', 'zh'))

  let requests = 0
  let release!: () => void
  const pendingResponse = new Promise<void>((resolve) => {
    release = resolve
  })
  // Keep production preview policy unchanged. Exercise the browser's request
  // lifecycle with a controlled response, without executing another draft.
  await page.route('**/api/execution-capabilities', async (route) => {
    const response = await route.fetch()
    await route.fulfill({
      response,
      json: { ...(await response.json()), previewEnabled: true },
    })
  })
  await page.route('**/api/executions/preview', async (route) => {
    requests += 1
    if (requests !== 1) {
      await route.abort()
      return
    }
    await pendingResponse
    await route.fulfill({
      json: {
        success: true,
        message: 'ok',
        traceId: 'preview-test',
        invocationId: 'preview-test',
        durationMs: 1,
        routing: { namespace: 'default' },
        processCode: 'learn.tbbpm.greeting',
        result: { message: 'Hello, World' },
      },
    })
  })

  try {
    await page.goto('/learn/examples/learn.tbbpm.greeting')
    const actions = page.getByRole('region', { name: '快捷操作' })
    await actions.getByRole('button', { name: /执行流程$/ }).click()
    await expect.poll(() => requests).toBe(1)

    await actions.getByRole('button', { name: /在设计器中打开$/ }).click()
    await expect(page.locator('.x6-graph')).toBeVisible()
    await page.getByRole('button', { name: /调试流程$/ }).click()
    const modes = page.locator('.flow-debugger-mode-switch')
    await modes.getByText('服务器执行', { exact: true }).click()
    const run = page.getByRole('button', { name: /在服务器运行草稿$/ })
    await expect(run).toBeDisabled()
    await expect(page.getByText('正在等待已有预览请求的响应。切换页面不会取消请求。')).toBeVisible()

    await modes.getByText('浏览器模拟', { exact: true }).click()
    await expect(run).toHaveCount(0)
    await modes.getByText('服务器执行', { exact: true }).click()
    await expect(run).toBeDisabled()
    await page.getByRole('button', { name: /清空日志$/ }).click()
    await expect(run).toBeDisabled()

    await page.getByRole('button', { name: /验证流程$/ }).click()
    await expect(run).toHaveCount(0)
    await page.getByRole('button', { name: /调试流程$/ }).click()
    await modes.getByText('服务器执行', { exact: true }).click()
    await expect(run).toBeDisabled()
    expect(requests).toBe(1)

    release()
    await expect(run).toBeEnabled()
    await expect(page.locator('.engine-debug-result')).toHaveCount(0)
    expect(requests).toBe(1)
  } finally {
    release()
  }
})
