import { expect, test } from '@playwright/test'

import type { components } from '../src/shared/contracts/generated/workbenchServerOpenApi'

test('Durable admission retains identity after an uncertain response and reads frozen source', async ({
  page,
}) => {
  let admittedId = ''
  let admissions = 0
  let resultReads = 0
  const now = '2026-10-14T12:00:00Z'
  const run = (): components['schemas']['DurableRunResponse'] => ({
    runId: admittedId,
    namespace: 'default',
    processCode: 'durable.smoke',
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
  await page.route('**/api/execution-capabilities', (route) =>
    route.fulfill({
      json: {
        target: 'DURABLE',
        environment: 'PRODUCTION',
        admissionEnabled: true,
        previewEnabled: false,
        resultsEnabled: true,
        operatorEnabled: false,
        routeCompletion: 'AUTHORITY_VISIBLE',
      },
    })
  )
  await page.route('**/api/durable/**', async (route) => {
    const path = new URL(route.request().url()).pathname
    if (route.request().method() === 'POST') {
      admissions += 1
      const body = route.request().postDataJSON() as { runId: string; routing: { version: string } }
      admittedId = body.runId
      expect(body.routing).toEqual({ version: 'v1' })
      expect(page.url()).toContain(admittedId)
      // Admission succeeded, but the response did not reach the browser.
      await route.abort('failed')
    } else if (path.endsWith('/definition')) {
      await route.fulfill({
        json: {
          runId: admittedId,
          namespace: 'default',
          processCode: 'durable.smoke',
          version: 'v1',
          modelType: 'TBBPM',
          definitionDigest: 'a'.repeat(64),
          xml: '<bpm code="frozen.original"/>',
          aliasOrigin: {
            alias: 'production',
            revision: '7',
            target: 'STABLE',
            selectionReason: 'STABLE_ONLY',
            targetingPolicy: null,
          },
        } satisfies components['schemas']['DurableRunDefinitionResponse'],
      })
    } else if (path.endsWith('/timeline')) {
      await route.fulfill({
        json: {
          runId: admittedId,
          items: [{ sequence: '1', code: 'RUN_CREATED', recordedAt: now }],
          snapshotSequence: '1',
          nextCursor: null,
        } satisfies components['schemas']['DurableTimelineResponse'],
      })
    } else if (
      path.endsWith('/active-work') ||
      path.endsWith('/outbox') ||
      path.endsWith('/runs')
    ) {
      await route.fulfill({ json: { items: [], nextCursor: null } })
    } else if (path.endsWith('/result')) {
      resultReads += 1
      if (resultReads === 1) {
        await route.fulfill({ json: { runId: admittedId, outcome: 'NOT_COMPLETED' } })
      } else {
        await route.fulfill({
          contentType: 'application/json',
          body: `{"runId":"${admittedId}","outcome":"SUCCEEDED","output":{"large":9007199254740993,"amount":1.00}}`,
        })
      }
    } else {
      await route.fulfill({ json: run() })
    }
  })
  await page.goto('/operate/durable-runs?code=durable.smoke&version=v1')
  await page.getByRole('button', { name: '启动运行', exact: true }).click()
  await expect(page.getByText('WAITING', { exact: true })).toBeVisible()
  await expect(page.getByRole('cell', { name: 'RUN_CREATED', exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: '暂停', exact: true })).toHaveCount(0)
  expect(admissions).toBe(1)
  expect(resultReads).toBe(0)
  await page.getByText('流程定义与来源', { exact: true }).click()
  await expect(page.getByText('<bpm code="frozen.original"/>', { exact: true })).toBeVisible()
  await expect(page.getByText(/production · r7/)).toBeVisible()
  await page.getByRole('button', { name: '读取结果', exact: true }).click()
  await expect(page.getByText(/NOT_COMPLETED/)).toBeVisible()
  await page.getByRole('button', { name: '读取结果', exact: true }).click()
  await page.getByText(/· SUCCEEDED/).click()
  await expect(page.locator('pre').filter({ hasText: '9007199254740993' })).toHaveText(
    `{"runId":"${admittedId}","outcome":"SUCCEEDED","output":{"large":9007199254740993,"amount":1.00}}`
  )
  await page.reload()
  await expect(page.getByText('WAITING', { exact: true })).toBeVisible()
  await expect(page.getByRole('cell', { name: 'RUN_CREATED', exact: true })).toBeVisible()
  expect(admissions).toBe(1)
  expect(resultReads).toBe(2)
  await page.screenshot({ path: test.info().outputPath('durable-run.png'), fullPage: true })
})

test('Execution Lens resolves only the selected Effect with confirmed evidence and exact revision', async ({
  page,
}) => {
  const runId = '5296dccf-5a13-4aef-929c-271f5dce4872'
  const now = '2026-10-14T12:00:00Z'
  let resolved = false
  let failedPage = false

  // A frozen definition large enough to exceed the overview rendering budget.
  const prepareSteps = Array.from({ length: 120 }, (_, index) => {
    const next = index === 119 ? 'charge' : `prepare_${index + 1}`
    return `<waitTask id="prepare_${index}" name="Prepare ${index}" event="prepared" g="${(index + 1) * 180},0,150,60"><transition to="${next}"/></waitTask>`
  }).join('')
  const frozenXml =
    '<bpm code="durable.review"><start id="start" g="0,0,32,32"><transition to="prepare_0"/></start>' +
    prepareSteps +
    '<autoTask id="charge" name="Charge" g="21780,0,150,60"><transition to="end"/></autoTask><end id="end" g="21960,0,32,32"/></bpm>'
  const run = (): components['schemas']['DurableRunResponse'] => ({
    runId,
    namespace: 'default',
    processCode: 'durable.review',
    version: 'v1',
    status: 'WAITING',
    control: { state: 'ACTIVE', revision: '0' },
    activeWork: {
      empty: resolved,
      waits: 0,
      timers: 0,
      effects: resolved ? 0 : 2,
      runningEffects: 0,
      unknownEffects: resolved ? 0 : 2,
      reviewRequiredEffects: resolved ? 0 : 2,
    },
    availableAt: now,
    createdAt: now,
    updatedAt: now,
  })
  const work = ['first', 'second'].map(
    (name, index): components['schemas']['DurableActiveWorkResponse'] => ({
      kind: 'EFFECT',
      effect: {
        effectId: `effect-${name}`,
        frontierId: `frontier-${name}`,
        elementId: 'charge',
        occurrenceSequence: (9007199254740992n + BigInt(index)).toString(),
        status: 'UNKNOWN',
        dispatchAttempts: 1,
        reconcileAttempts: 0,
        reviewRevision: (9007199254740996n + BigInt(index)).toString(),
        reviewRequiredAt: now,
        reviewReason: 'UNKNOWN',
      },
    })
  )
  await page.route('**/api/execution-capabilities', (route) =>
    route.fulfill({
      json: {
        target: 'DURABLE',
        environment: 'PRODUCTION',
        admissionEnabled: true,
        previewEnabled: false,
        resultsEnabled: false,
        operatorEnabled: true,
        routeCompletion: 'AUTHORITY_VISIBLE',
      },
    })
  )
  await page.route('**/api/durable/**', async (route) => {
    const url = new URL(route.request().url())
    if (route.request().method() === 'POST') {
      expect(url.pathname).toBe(`/api/durable/runs/${runId}/effects/effect-second/resolve`)
      expect(route.request().postDataJSON()).toEqual({
        expectedReviewRevision: '9007199254740997',
        decision: 'CONFIRM_NOT_EXECUTED_RETRY',
        reason: 'External ledger verified',
        result: {},
      })
      resolved = true
      await route.fulfill({ json: run() })
    } else if (url.pathname.endsWith('/definition')) {
      await route.fulfill({
        json: {
          runId,
          namespace: 'default',
          processCode: 'durable.review',
          version: 'v1',
          modelType: 'TBBPM',
          definitionDigest: 'b'.repeat(64),
          xml: frozenXml,
        } satisfies components['schemas']['DurableRunDefinitionResponse'],
      })
    } else if (url.pathname.endsWith('/active-work')) {
      if (url.searchParams.has('cursor') && !failedPage) {
        failedPage = true
        await route.fulfill({ status: 503, json: { message: 'Page unavailable' } })
        return
      }
      await route.fulfill({
        json: {
          items: resolved ? [] : work,
          nextCursor: resolved || failedPage ? null : 'next-page',
        },
      })
    } else if (url.pathname.endsWith('/timeline')) {
      await route.fulfill({
        json: { runId, items: [], snapshotSequence: '1', nextCursor: null },
      })
    } else {
      await route.fulfill({ json: run() })
    }
  })
  await page.goto(`/operate/durable-runs?runId=${runId}`)
  const evidence = page.getByRole('region', { name: '所选节点的运行详情' })
  const list = page.getByTestId('lens-occurrence-list')
  const active = page.getByRole('region', { name: '未完成工作', exact: true })
  await list.getByRole('button', { name: /frontier-second/ }).click()
  const topology = page.getByTestId('durable-lens-graph')
  await expect(topology).toHaveAttribute('data-topology-view', 'context')
  await expect(topology.locator('[data-element-id]')).toHaveCount(3)
  await expect(topology.locator('[data-element-id="prepare_119"]')).toHaveCount(1)
  await expect(topology.locator('[data-element-id="charge"]')).toHaveAttribute(
    'data-selected',
    'true'
  )
  await expect(topology.locator('[data-connection-id]')).toHaveCount(2)
  await expect(
    page.getByText('当前作用域共 123 个节点，此图只显示 3 个', { exact: false })
  ).toBeVisible()
  // Locate a neutral node outside the rendered neighborhood without selecting a different run occurrence.
  const picker = page.getByRole('combobox', { name: '在流程图中定位' })
  await picker.fill('prepare_0')
  // Ant Design's virtual list exposes a separate accessibility mirror.
  // Exercise the real keyboard selection instead of targeting that mirror.
  await expect(
    page.locator('.ant-select-item-option-content').filter({ hasText: /^Prepare 0 · prepare_0$/ })
  ).toBeVisible()
  await picker.press('Enter')
  await expect(topology.locator('[data-element-id="prepare_0"]')).toHaveAttribute(
    'data-selected',
    'true'
  )
  await expect(topology.locator('[data-active="true"]')).toHaveCount(0)
  await expect(evidence.getByRole('button', { name: '核实并处置' })).toHaveCount(0)
  await list.getByRole('button', { name: /frontier-second/ }).click()
  await expect(topology.locator('[data-element-id="charge"]')).toHaveAttribute(
    'data-selected',
    'true'
  )

  await page
    .getByRole('region', { name: '流程运行图' })
    .screenshot({ path: test.info().outputPath('large-lens-context.png') })

  await expect(evidence.getByText('effect-second', { exact: true })).toBeVisible()
  await expect(evidence.getByRole('button', { name: '核实并处置' })).toBeVisible()

  await active.getByRole('button', { name: '下一页' }).click()
  await expect(active.getByText('无法加载未完成工作，暂未确认完整列表。')).toBeVisible()
  await expect(topology).toHaveAttribute('data-topology-view', 'context')
  await expect(topology.locator('[data-active="true"]')).toHaveCount(0)

  await expect(active.getByRole('button', { name: '核实并处置' })).toHaveCount(0)
  await expect(evidence.getByRole('button', { name: '核实并处置' })).toHaveCount(0)
  await active.getByRole('button', { name: /^重\s*试$/ }).click()

  await expect(evidence.getByText('effect-second', { exact: true })).toBeVisible()
  await evidence.getByRole('button', { name: '核实并处置' }).click()
  const dialog = page.getByRole('dialog', { name: '核实并处置' })
  await expect(dialog.getByText('effect-second', { exact: true })).toBeVisible()
  await expect(dialog.getByText('9007199254740997', { exact: true })).toBeVisible()
  await expect(dialog.getByText('effect-first', { exact: true })).toHaveCount(0)
  const resultField = dialog.getByLabel('已确认的成功结果（JSON）')
  await expect(resultField).toHaveCount(0)
  await dialog.getByRole('combobox').click()
  await page.getByText('确认外部操作成功', { exact: true }).click()
  await expect(resultField).toBeVisible()
  await resultField.fill('{"receipt":"not submitted"}')
  await dialog.getByRole('combobox').click()
  await page.getByText('确认未执行，允许重试', { exact: true }).click()
  await expect(resultField).toHaveCount(0)
  await dialog.getByRole('combobox').click()
  await page.getByText('确认外部操作成功', { exact: true }).click()
  await expect(resultField).toHaveValue('')
  await dialog.getByRole('combobox').click()
  await page.getByText('确认未执行，允许重试', { exact: true }).click()
  await expect(resultField).toHaveCount(0)
  await dialog.getByLabel('处置原因').fill('External ledger verified')
  await dialog.getByRole('button', { name: /确\s*定|OK/ }).click()
  await expect(dialog).not.toBeVisible()
  await expect(evidence.getByRole('button', { name: '核实并处置' })).toHaveCount(0)
  expect(resolved).toBe(true)
})
