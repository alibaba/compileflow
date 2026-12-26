import { createHash } from 'node:crypto'

import { expect, test, type Locator, type Page } from '@playwright/test'

import { assertNoPageErrors, trackErrors } from '../journey-helpers'

const code = 'example.local.review'
const privateValue = 'customer-only-value-49217'
const field = 'payableCents'
const markers = [code, privateValue, 'private-sample-']

// Keep the original wire order. The UI puts changes first, and two distinct
// sites call the same target. Matching by display position or callee is wrong.
function report(showValues = false) {
  const pricing = {
    caller: code,
    before: 'example.pricing',
    after: 'example.pricing',
    beforeDigest: 'c'.repeat(64),
    afterDigest: 'd'.repeat(64),
    status: 'CHANGED',
  }
  const sample = (number: number, beforeCalls: number[], afterCalls: number[] | null) => ({
    number,
    name: showValues ? 'private-sample-' + number : null,
    beforeCalls,
    afterCalls,
    beforeStatus: 'PASS',
    afterStatus: afterCalls === null ? 'EXECUTION_FAILED' : 'PASS',
    status: afterCalls === null ? 'INCOMPLETE' : 'UNCHANGED',
    fields: [],
    before: showValues ? {} : null,
    after: showValues && afterCalls !== null ? {} : null,
  })
  return {
    schemaVersion: 1,
    casesSha256: '9'.repeat(64),
    verdict: 'FAIL',
    contract: null,
    model: 'TBBPM',
    code,
    beforeDigest: 'a'.repeat(64),
    afterDigest: 'b'.repeat(64),
    calls: [
      {
        caller: code,
        nodeId: 'audit',
        before: 'example.audit',
        after: 'example.audit',
        beforeDigest: 'e'.repeat(64),
        afterDigest: 'e'.repeat(64),
        status: 'UNCHANGED',
      },
      { ...pricing, nodeId: 'domesticPrice' },
      { ...pricing, nodeId: 'exportPrice' },
      {
        caller: code,
        nodeId: 'tax',
        before: null,
        after: 'example.tax',
        beforeDigest: null,
        afterDigest: 'f'.repeat(64),
        status: 'ADDED',
      },
    ],
    cases: [
      {
        ...sample(1, [0, 1], [0, 2]),
        status: 'CHANGED',
        afterStatus: 'OUTPUT_MISMATCH',
        fields: [field],
        before: showValues ? { [field]: '9007199254740993' } : null,
        after: showValues ? { [field]: JSON.stringify(privateValue) } : null,
      },
      sample(2, [1], [1]),
      sample(3, [2], []),
      sample(4, [2], null),
      sample(5, [], []),
    ],
    passed: 3,
    failed: 2,
    changed: 1,
    incomplete: 1,
    showValues,
    requireCallCoverage: false,
    coverageGaps: 1,
  }
}

async function openReview(page: Page, language: 'en' | 'zh' = 'en') {
  const errors = trackErrors(page)
  const unexpected: string[] = []
  await page.addInitScript((lang) => localStorage.setItem('compileflow:language', lang), language)
  await page.route(
    (url) => url.pathname.startsWith('/api/'),
    async (route) => {
      const path = new URL(route.request().url()).pathname
      if (route.request().method() === 'GET') {
        if (path === '/api/execution-capabilities') {
          return route.fulfill({
            json: {
              target: 'PROCESS',
              environment: 'PREVIEW',
              routeCompletion: 'LOCAL_EXECUTABLE',
              admissionEnabled: false,
              previewEnabled: true,
              resultsEnabled: false,
              operatorEnabled: false,
            },
          })
        }
        if (path === '/api/processes') {
          return route.fulfill({ json: { data: [], page: 1, pageSize: 10, total: 0 } })
        }
      }
      unexpected.push(route.request().method() + ' ' + path)
      await route.abort()
    }
  )
  await Promise.all([
    page.waitForResponse((response) => new URL(response.url()).pathname === '/api/processes'),
    page.goto('/operate/processes'),
  ])
  const title = language === 'en' ? 'Review changes' : '变更审查'
  const open = page.getByRole('button', { name: new RegExp(title + '$') })
  const dialog = page.getByRole('dialog', { name: title })
  await expect(open).toBeVisible()
  page.on('console', (message) => {
    if (markers.some((marker) => message.text().includes(marker))) unexpected.push('console')
  })
  page.on('request', (request) => {
    if (
      request.method() !== 'GET' ||
      ['xhr', 'fetch', 'ping'].includes(request.resourceType()) ||
      markers.some((marker) => request.url().includes(marker))
    ) {
      unexpected.push(request.method() + ' ' + request.resourceType())
    }
  })
  await open.click()
  await expect(dialog).toBeVisible()
  async function verifyLocal() {
    expect(unexpected).toEqual([])
    const saved = await page.context().storageState({ indexedDB: true })
    const session = await page.evaluate(() => JSON.stringify(sessionStorage))
    const state = JSON.stringify([saved, session, page.url()])
    for (const marker of markers) expect(state).not.toContain(marker)
    await assertNoPageErrors(errors)
  }
  return { dialog, open, verifyLocal }
}

async function chooseFile(dialog: Locator, contents: unknown, replace = false) {
  const name = replace ? /Replace report|更换报告/ : /Choose report|选择对比报告/
  const [chooser] = await Promise.all([
    dialog.page().waitForEvent('filechooser'),
    dialog.getByRole('button', { name }).click(),
  ])
  await chooser.setFiles({
    name: 'review.json',
    mimeType: 'application/json',
    buffer: Buffer.from(JSON.stringify(contents)),
  })
}

test('local comparison follows original call indices across both sides and distinguishes unknown paths', async ({
  page,
}) => {
  const { dialog, verifyLocal } = await openReview(page)
  await chooseFile(dialog, report())
  const calls = dialog.getByTestId('comparison-call')
  const cases = dialog.getByTestId('comparison-case')
  const matching = (site: string) =>
    calls.filter({ hasText: site }).getByRole('button', { name: 'Show matching cases' })
  const visits = (row: number) => cases.nth(row).getByText(/^(Hit|Not hit|Unverified)$/)
  await expect(calls).toHaveCount(4)
  await expect(dialog).toContainText('Case names and values hidden')
  await expect(dialog).toContainText('Changed sites missing coverage evidence: 1')
  await expect(matching('tax')).toBeDisabled()
  await matching('domesticPrice').click()
  await expect(cases).toHaveText([/#1/, /#2/])
  await expect(visits(0)).toHaveText(['Hit', 'Not hit'])
  await expect(visits(1)).toHaveText(['Hit', 'Hit'])
  await cases.first().getByRole('button', { name: 'View field changes' }).click()
  await expect(cases.first()).toContainText(field)
  await matching('exportPrice').click()
  await expect(cases).toHaveText([/#1/, /#3/, /#4/])
  await expect(visits(0)).toHaveText(['Not hit', 'Hit'])
  await expect(visits(1)).toHaveText(['Hit', 'Not hit'])
  await expect(visits(2)).toHaveText(['Hit', 'Unverified'])
  await dialog.getByRole('button', { name: 'Unverified' }).click()
  await expect(cases).toHaveText([/#4/])
  await dialog.getByRole('button', { name: /Changed outputs/ }).click()
  await expect(cases).toHaveText([/#1/])
  await dialog.getByRole('button', { name: 'Clear call filter' }).click()
  await expect(cases).toHaveCount(5)
  await verifyLocal()
})

test('private values stay local and a rejected replacement clears stale results', async ({
  page,
}) => {
  const { dialog, open, verifyLocal } = await openReview(page)
  const data = report(true)
  await chooseFile(dialog, data)
  await expect(dialog).toContainText('private-sample-1')
  await expect(dialog).not.toContainText(privateValue)
  await dialog.getByRole('button', { name: 'View field changes' }).click()
  await expect(dialog).toContainText('9007199254740993')
  await expect(dialog).toContainText(privateValue)
  await verifyLocal()

  data.cases[0].afterCalls = [data.calls.length]
  await chooseFile(dialog, data, true)
  await expect(dialog.getByRole('alert')).toContainText('Could not read comparison report')
  await expect(dialog.getByTestId('comparison-case')).toHaveCount(0)
  await expect(dialog.getByTestId('comparison-call')).toHaveCount(0)
  await expect(dialog).not.toContainText(privateValue)
  await chooseFile(dialog, report())
  await expect(dialog.getByTestId('comparison-call')).toHaveCount(4)
  await dialog.getByRole('button', { name: 'Close', exact: true }).click()
  await open.click()
  await expect(dialog.getByRole('button', { name: /Choose report/ })).toBeVisible()
  await expect(dialog.getByTestId('comparison-case')).toHaveCount(0)
  await verifyLocal()
})

test('narrow change review keeps call selection and case details readable', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  const { dialog, verifyLocal } = await openReview(page, 'zh')
  const data = report()
  data.calls[1].nodeId = 'domesticPriceForInternationalShippingWithLongCustomerReferences'
  await chooseFile(dialog, data)
  const call = dialog.getByTestId('comparison-call').filter({ hasText: data.calls[1].nodeId })
  await call.scrollIntoViewIfNeeded()
  await page.screenshot({ path: test.info().outputPath('review-call-390.png') })
  await call.getByRole('button', { name: '查看相关用例' }).click()
  const cases = dialog.getByTestId('comparison-case')
  await expect(cases).toHaveText([/#1/, /#2/])
  await cases.first().getByRole('button', { name: '查看字段差异' }).click()
  await expect(cases.first()).toContainText(field)
  await cases.first().scrollIntoViewIfNeeded()
  await page.screenshot({ path: test.info().outputPath('review-case-390.png') })
  for (const element of [dialog, call, cases.first()]) {
    expect(
      await element.evaluate((el) => {
        const box = el.getBoundingClientRect()
        return box.left >= -1 && box.right <= innerWidth + 1 && el.scrollWidth <= el.clientWidth + 1
      })
    ).toBe(true)
  }
  await verifyLocal()
})

test('independent business checks expose a failing price boundary on a narrow screen', async ({
  page,
}) => {
  await page.setViewportSize({ width: 390, height: 844 })
  const { dialog, verifyLocal } = await openReview(page, 'zh')
  const data = report(true)
  const rulesFile = Buffer.from(JSON.stringify({ id: 'private-sample-gold', field }) + '\n')
  const casesFile = Buffer.from(JSON.stringify([{ name: privateValue }]))
  const example = {
    sample: 2,
    conflictingCases: [1, 2],
    at: '1500',
    previousAt: '1499',
    previous: '1350',
    before: '1350',
    after: '1200',
  }
  const contract = {
    sha256: createHash('sha256').update(rulesFile).digest('hex'),
    status: 'FAIL',
    probes: [
      {
        id: 'private-sample-gold',
        vary: 'subtotalCents',
        samples: 3,
        rules: [
          {
            kind: 'NON_DECREASING',
            field,
            limit: null,
            violations: 1,
            incomplete: 0,
            firstViolation: example,
            firstIncomplete: null,
          },
        ],
      },
    ],
  }
  const review = {
    ...data,
    casesSha256: createHash('sha256').update(casesFile).digest('hex'),
    contract,
    calls: [],
    cases: [
      { ...data.cases[1], number: 1, beforeCalls: [], afterCalls: [] },
      {
        ...data.cases[0],
        number: 2,
        beforeCalls: [],
        afterCalls: [],
        afterStatus: 'PASS',
        before: { [field]: '1350' },
        after: { [field]: '1200' },
      },
    ],
    passed: 2,
    changed: 1,
    failed: 0,
    incomplete: 0,
    coverageGaps: 0,
  }
  await chooseFile(dialog, review)
  const rule = dialog.getByTestId('comparison-rule')
  await expect(dialog).toContainText('本次检查未通过')
  await expect(dialog).toContainText('2 / 2')
  await expect(rule).toContainText('首个反例 · 样本 #2')
  await expect(rule).toContainText('用例 #1 → #2 的预期结果与这条规则冲突。请先确认业务要求。')
  await expect(rule).toContainText('1499 → 1500')
  await expect(rule).toContainText('1350 → 1200')
  await rule.scrollIntoViewIfNeeded()
  await page.screenshot({ path: test.info().outputPath('review-threshold-390.png') })
  expect(await rule.evaluate((el) => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
  await dialog.locator('summary').filter({ hasText: '输入文件摘要' }).click()
  const check = (label: string, buffer: Buffer) =>
    dialog.getByLabel(label, { exact: true }).setInputFiles({
      name: 'source.json',
      mimeType: 'application/json',
      buffer,
    })
  await check('核对规则文件', rulesFile.subarray(0, -1))
  await expect(dialog).toContainText('摘要不一致')
  await check('核对用例文件', casesFile)
  await check('核对规则文件', rulesFile)
  await expect(dialog.getByText('摘要一致', { exact: true })).toHaveCount(2)
  await expect(dialog).toContainText('本次检查未通过')
  await chooseFile(dialog, { ...review, verdict: 'PASS' }, true)
  await expect(dialog.getByRole('alert')).toContainText('无法读取对比报告')
  await expect(rule).toHaveCount(0)
  await verifyLocal()
})
