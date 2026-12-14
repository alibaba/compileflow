import { expect, test } from '@playwright/test'

import type { ProcessSummary, ProcessVersion } from '../../src/shared/contracts'
import { assertNoPageErrors, trackErrors } from '../journey-helpers'

const process: ProcessSummary = {
  code: 'publication.projection.review',
  name: 'Projection retry fixture',
  revision: 'c0f9e42b-e0e1-4fae-8be6-7097d47a7d13',
  type: 'TBBPM',
  tags: [],
  createdAt: '2026-12-12T00:00:00Z',
  updatedAt: '2026-12-12T00:00:00Z',
  createdBy: 'fixture',
}
const version: ProcessVersion = {
  processCode: process.code,
  version: 'saved-version-1',
  modelType: 'TBBPM',
  createdAt: '2026-12-12T00:00:00Z',
  publishedBy: 'fixture',
}
const labels = {
  zh: {
    more: '更多',
    publish: /发布$/,
    pending: '版本已保存，制品投影尚未完成。',
    retry: '请在当前页面对同一草稿修订重试发布，系统会沿用已保存的版本。确认投影完成后再调整路由。',
    success: '流程已发布',
  },
  en: {
    more: 'More',
    publish: /Publish$/,
    pending: 'Version saved. Artifact projection is incomplete.',
    retry:
      'Retry publication of this draft revision on this page to reuse the saved version. Wait for projection to complete before changing the route.',
    success: 'Process published',
  },
} as const

for (const language of ['zh', 'en'] as const) {
  test(
    'committed publication projection retries the same request in ' + language,
    async ({ page }, testInfo) => {
      const text = labels[language]
      const errors = trackErrors(page)
      const publicationRequests: Array<{ key: string | undefined; body: unknown }> = []
      const unexpectedRequests: string[] = []
      let processReads = 0
      await page.addInitScript(
        (value) => localStorage.setItem('compileflow:language', value),
        language
      )
      await page.setViewportSize({ width: 1440, height: 1000 })
      await page.route('**/api/**', async (route) => {
        const request = route.request()
        const path = new URL(request.url()).pathname
        const method = request.method()
        if (method === 'GET' && path === '/api/execution-capabilities') {
          await route.fulfill({
            json: {
              target: 'PROCESS',
              environment: 'PREVIEW',
              admissionEnabled: false,
              previewEnabled: true,
              resultsEnabled: false,
              operatorEnabled: false,
              routeCompletion: 'LOCAL_EXECUTABLE',
            },
          })
        } else if (method === 'GET' && path === '/api/processes') {
          processReads++
          await route.fulfill({ json: { data: [process], page: 1, pageSize: 10, total: 1 } })
        } else if (
          method === 'POST' &&
          path === '/api/processes/' + process.code + '/publish' &&
          publicationRequests.length < 2
        ) {
          publicationRequests.push({
            key: request.headers()['idempotency-key'],
            body: request.postDataJSON(),
          })
          await route.fulfill(
            publicationRequests.length === 1
              ? {
                  status: 503,
                  json: {
                    type: 'about:blank',
                    title: 'Artifact projection incomplete',
                    status: 503,
                    detail: 'The saved version is waiting for artifact projection.',
                    code: 'ARTIFACT_PROJECTION_FAILED',
                    commitOutcome: 'COMMITTED',
                  },
                }
              : { json: version }
          )
        } else {
          unexpectedRequests.push(method + ' ' + path)
          await route.fulfill({ status: 503, json: { message: 'Unexpected fixture request' } })
        }
      })

      await page.goto('/operate/processes')
      const row = page.getByRole('row').filter({ hasText: process.name })
      await expect(row).toBeVisible()
      const publish = async () => {
        await row
          .getByRole('button', { name: text.more + ': ' + process.name, exact: true })
          .click()
        await page.getByRole('menuitem', { name: text.publish }).click()
      }

      await publish()
      const warning = page
        .getByRole('main')
        .locator('.ant-alert-warning')
        .filter({ hasText: text.pending })
      await expect(warning).toBeVisible()
      await expect(warning).toContainText(process.code)
      await expect(warning).toContainText(text.retry)
      await expect(page.getByRole('main').locator('.ant-alert-error')).toHaveCount(0)
      expect(publicationRequests).toHaveLength(1)
      expect(publicationRequests[0]!.key).toMatch(/\S/)
      expect(publicationRequests[0]!.body).toEqual({ expectedRevision: process.revision })

      const readsBeforeRetry = processReads
      await publish()
      await expect.poll(() => publicationRequests.length).toBe(2)
      await expect(page.getByText(text.success, { exact: true })).toBeVisible()
      await expect(warning).toHaveCount(0)
      await expect(page.getByRole('main').locator('.ant-alert-error')).toHaveCount(0)
      await expect.poll(() => processReads).toBeGreaterThan(readsBeforeRetry)
      expect(publicationRequests[1]).toEqual(publicationRequests[0])
      expect(unexpectedRequests).toEqual([])
      await assertNoPageErrors(errors)
      await testInfo.attach('publication-retry-identity.json', {
        body: JSON.stringify({
          processCode: process.code,
          expectedRevision: process.revision,
          servedVersion: version.version,
          requests: publicationRequests,
        }),
        contentType: 'application/json',
      })
    }
  )
}
