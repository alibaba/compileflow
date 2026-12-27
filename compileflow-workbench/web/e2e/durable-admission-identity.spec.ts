import { expect, test } from '@playwright/test'

import type { components } from '../src/shared/contracts/generated/workbenchServerOpenApi'

test('a pending Durable admission belongs only to its reserved Run during browser history navigation', async ({
  page,
}) => {
  // All Durable responses are controlled locally. This fixture cannot submit a
  // mutation to a real host, and the delayed response exposes the UI race.
  const previousId = '7296dccf-5a13-4aef-929c-271f5dce4872'
  const now = '2026-11-30T06:00:00Z'
  let admittedId = ''
  let admissions = 0
  let release!: () => void
  const pending = new Promise<void>((resolve) => {
    release = resolve
  })
  const codeFor = (runId: string) =>
    runId === previousId ? 'durable.previous' : 'durable.navigation'
  const run = (runId: string): components['schemas']['DurableRunResponse'] => ({
    runId,
    namespace: 'default',
    processCode: codeFor(runId),
    version: 'v1',
    status: 'WAITING',
    control: { state: 'ACTIVE', revision: '0' },
    activeWork: {
      empty: false,
      waits: 0,
      timers: 1,
      effects: 0,
      runningEffects: 0,
      unknownEffects: 0,
      reviewRequiredEffects: 0,
    },
    availableAt: now,
    createdAt: now,
    updatedAt: now,
  })
  await page.addInitScript(() => localStorage.setItem('compileflow:language', 'en'))
  await page.route('**/api/execution-capabilities', (route) =>
    route.fulfill({
      json: {
        target: 'DURABLE',
        environment: 'PRODUCTION',
        admissionEnabled: true,
        previewEnabled: false,
        resultsEnabled: false,
        operatorEnabled: false,
        routeCompletion: 'AUTHORITY_VISIBLE',
      },
    })
  )
  await page.route('**/api/durable/**', async (route) => {
    const path = new URL(route.request().url()).pathname
    if (route.request().method() === 'POST') {
      expect(path).toBe('/api/durable/runs')
      admissions += 1
      admittedId = (route.request().postDataJSON() as { runId: string }).runId
      await pending
      await route.abort('failed')
      return
    }
    if (path.endsWith('/runs')) {
      await route.fulfill({ json: { items: [run(previousId)], nextCursor: null } })
      return
    }
    const runId = path.split('/')[4] ?? ''
    expect([previousId, admittedId]).toContain(runId)
    if (path.endsWith('/timeline')) {
      await route.fulfill({
        json: {
          runId,
          snapshotSequence: '1',
          items: [{ sequence: '1', code: 'RUN_CREATED', recordedAt: now }],
          nextCursor: null,
        } satisfies components['schemas']['DurableTimelineResponse'],
      })
    } else if (path.endsWith('/definition')) {
      await route.fulfill({
        json: {
          runId,
          namespace: 'default',
          processCode: codeFor(runId),
          version: 'v1',
          modelType: 'TBBPM',
          definitionDigest: 'a'.repeat(64),
          xml: '<bpm code="' + codeFor(runId) + '"/>',
        } satisfies components['schemas']['DurableRunDefinitionResponse'],
      })
    } else if (path.endsWith('/active-work')) {
      await route.fulfill({ json: { items: [], nextCursor: null } })
    } else {
      await route.fulfill({ json: run(runId) })
    }
  })

  try {
    await page.goto(
      '/operate/durable-runs?runId=' + previousId + '&code=durable.navigation&version=v1'
    )
    const previousHeading = page.getByRole('heading', { name: 'durable.previous', exact: true })
    await expect(previousHeading).toBeVisible()
    await page.getByRole('button', { name: /Back to runs/i }).click()
    const start = page.getByRole('button', { name: /Start run/i })
    await expect(start).toBeEnabled()
    await start.click()
    await expect.poll(() => admittedId).not.toBe('')
    await expect(page).toHaveURL(new RegExp('runId=' + admittedId))
    await expect(page.getByText('Allocated Run ID:', { exact: true })).toBeVisible()
    await page.goBack()
    await expect(start).toBeDisabled()
    await page.goBack()
    await expect(page).toHaveURL(new RegExp('runId=' + previousId))
    await expect(previousHeading).toBeVisible()
    await expect(page.getByText('Allocated Run ID:', { exact: true })).toHaveCount(0)
    const failed = page.waitForEvent('requestfailed', {
      predicate: (request) =>
        request.method() === 'POST' && new URL(request.url()).pathname === '/api/durable/runs',
    })
    release()
    await failed
    await expect(previousHeading).toBeVisible()
    await expect(page.locator('.ant-alert-error')).toHaveCount(0)
    await page.goForward()
    await page.goForward()
    await expect(page).toHaveURL(new RegExp('runId=' + admittedId))
    await expect(page.locator('.ant-alert-error')).toContainText(
      'The start result is uncertain. Query the same Run ID; start requests are not retried automatically.'
    )
    await expect(
      page.getByRole('heading', { name: 'durable.navigation', exact: true })
    ).toBeVisible()
    expect(admissions).toBe(1)
  } finally {
    release()
  }
})
