import { expect, test } from '@playwright/test'

for (const selector of ['version', 'alias'] as const) {
  test(
    'mock ' +
      selector +
      ' execution keeps exact parameters and querying does not create an attempt',
    async ({ page }, testInfo) => {
      const pageErrors: string[] = []
      page.on('pageerror', (error) => pageErrors.push(error.message))
      const params = '{"amount":1.00,"large":9007199254740993,"tiny":1e-400,"zero":-0.0}'
      await page.goto('/operate/executions?processCode=payment-process-tbbpm&version=v1')
      await expect(page.getByRole('heading', { name: '已发布流程执行', exact: true })).toBeVisible()
      if (selector === 'alias') {
        await page.getByRole('radio', { name: 'Alias', exact: true }).check()
        await page.getByLabel('版本或 Alias', { exact: true }).fill('production')
      }
      await page.getByLabel('输入参数 JSON', { exact: true }).fill(params)
      await page.getByRole('button', { name: '执行已发布流程', exact: true }).click()
      await expect(page).toHaveURL(/invocationId=/)
      await expect(page.getByText('已找到持久化调用记录', { exact: true })).toBeVisible()
      const invocationId = new URL(page.url()).searchParams.get('invocationId')!
      const readCurrent = () =>
        page.evaluate(async (id) => {
          // Read-only observation of the real Mock facade used by this page; no state injection.
          const modulePath = '/src/shared/api/processes.ts'
          const api = await import(modulePath)
          const document = await api.getAsyncInvocationDocument(id)
          const attempts = await api.listAsyncInvocationAttempts(id)
          return { status: document.status, json: document.json, attempts: attempts.data }
        }, invocationId)
      const before = await readCurrent()
      expect(before.status).toBe('succeeded')
      expect(before.json).toContain('"params":' + params)
      expect(before.attempts).toHaveLength(1)
      expect(before.attempts[0].sequence).toBe('1')
      await expect(page.locator('pre').last()).toContainText('"params":' + params)

      // AntD's exiting loading icon can temporarily remain in the accessible name.
      const query = page.getByRole('button', { name: /查询此调用$/ })
      for (let count = 0; count < 2; count++) {
        await expect(query).not.toHaveClass(/ant-btn-loading/)
        await query.click()
        await expect(query).not.toHaveClass(/ant-btn-loading/)
        await expect(page.getByText('已找到持久化调用记录', { exact: true })).toBeVisible()
        expect(await readCurrent()).toEqual(before)
        expect(new URL(page.url()).searchParams.get('invocationId')).toBe(invocationId)
      }
      expect(pageErrors).toEqual([])
      await page.screenshot({ path: testInfo.outputPath('mock-execution-query.png') })
    }
  )
}
