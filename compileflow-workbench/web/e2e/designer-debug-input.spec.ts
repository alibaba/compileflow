import { expect, test } from '@playwright/test'

import { assertNoPageErrors, trackErrors } from './journey-helpers'

const LONG_NAME = 'customerEligibilityAndRegionalMarketingPromotionSettlementReconciliationResult'
const LONG_VALUE = 'settlementReceipt'.repeat(12)
const LABELS = {
  zh: {
    importXml: '导入 XML',
    debug: '调试流程',
    variables: '初始变量（JSON）',
    start: /开始$/,
    completed: '已完成',
    failed: '错误',
    invalidParameter: /变量 total .*param/,
    expand: '展开属性面板',
    error: '请输入有效的 JSON 对象作为参数。',
  },
  en: {
    importXml: 'Import XML',
    debug: 'Debug flow',
    variables: 'Initial variables (JSON)',
    start: /Start$/,
    completed: 'Completed',
    failed: 'Error',
    invalidParameter: /Variable total .*param/,
    expand: 'Expand properties panel',
    error: 'Enter parameters as a valid JSON object.',
  },
} as const

function definition(model: 'tbbpm' | 'bpmn') {
  const prefix = model === 'tbbpm' ? '' : 'cf:'
  const inputs = `<${prefix}var name="${LONG_NAME}" dataType="java.util.Map" inOutType="param"/>
    <${prefix}var name="amount" dataType="Integer" inOutType="param"/>
    <${prefix}var name="total" dataType="Integer" inOutType="return" defaultValue="42"/>
    <${prefix}var name="temp" dataType="Integer" inOutType="inner"/>`
  if (model === 'tbbpm')
    return `<bpm code="audit.debug" name="Debug input">${inputs}<start id="start"><transition to="end"/></start><end id="end"/></bpm>`
  return `<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:cf="http://www.compileflow.org" targetNamespace="urn:debug"><process id="audit.debug" name="Debug input" isExecutable="true"><extensionElements>${inputs}</extensionElements><startEvent id="start"/><endEvent id="end"/><sequenceFlow id="enter" sourceRef="start" targetRef="end"/></process></definitions>`
}

for (const [model, language, theme] of [
  ['tbbpm', 'zh', 'light'],
  ['bpmn', 'en', 'dark'],
] as const) {
  test(`${model} ${language}: simulation rejects invalid inputs and keeps long results readable`, async ({
    page,
  }) => {
    const labels = LABELS[language]
    const errors = trackErrors(page)
    const writes: string[] = []
    await page.route(
      (url) => url.pathname.startsWith('/api/'),
      async (route) => {
        if (!['GET', 'HEAD'].includes(route.request().method()))
          writes.push(route.request().method())
        await route.fulfill({ status: 503, contentType: 'application/json', body: '{}' })
      }
    )
    await page.addInitScript(
      ({ language, theme }) => {
        localStorage.setItem('compileflow:language', language)
        localStorage.setItem('compileflow:theme', theme)
      },
      { language, theme }
    )
    await page.setViewportSize({ width: 1440, height: 900 })
    await page.goto(`/build/designer?source=new&modelType=${model}`)
    await expect(page.locator('.x6-graph')).toBeVisible({ timeout: 25_000 })
    const choosing = page.waitForEvent('filechooser')
    await page.locator('.header-more-btn').click()
    await page.getByText(labels.importXml, { exact: true }).click()
    await (
      await choosing
    ).setFiles({
      name: `debug.${model === 'tbbpm' ? 'bpm' : 'bpmn'}`,
      mimeType: 'application/xml',
      buffer: Buffer.from(definition(model)),
    })
    await expect(page.locator('.x6-node')).toHaveCount(2)
    await page.getByRole('button', { name: labels.debug, exact: true }).click()
    const debug = page.locator('.flow-debugger-panel')
    const input = debug.getByRole('textbox', { name: labels.variables, exact: true })
    const start = debug.getByRole('button', { name: labels.start })
    const result = debug
      .locator('.variable-item')
      .filter({ has: page.getByText(LONG_NAME, { exact: true }) })
    await expect(input).toHaveValue('{}')
    await input.fill('{"total":null}')
    await start.click()
    await expect(debug.getByText(labels.failed, { exact: true })).toBeVisible()
    await expect(page.getByText(labels.invalidParameter).first()).toBeVisible()
    await expect(debug.locator('.variable-item')).toHaveCount(0)

    await input.fill(JSON.stringify({ [LONG_NAME]: { receipt: LONG_VALUE }, amount: '7' }))
    await start.click()
    await expect(debug.getByText(labels.completed, { exact: true })).toBeVisible()
    await expect(result.locator('.variable-value')).toHaveText(
      JSON.stringify({ receipt: LONG_VALUE }, null, 2)
    )
    await expect(debug.locator('.variable-value').filter({ hasText: /^42$/ })).toHaveCount(1)
    await expect(debug.locator('.variable-value').filter({ hasText: /^7$/ })).toHaveCount(1)
    const originalResults = await debug.locator('.variable-item').allTextContents()

    for (const invalid of ['["alpha","beta"]', '7', 'null', '"text"', 'false', '{']) {
      await input.fill(invalid)
      await start.click()
      await expect(input).toHaveAttribute('aria-invalid', 'true')
      const description = await input.getAttribute('aria-describedby')
      expect(description).toBeTruthy()
      await expect(debug.getByText(labels.error, { exact: true })).toBeVisible()
      expect(await debug.locator('.variable-item').allTextContents()).toEqual(originalResults)
      await expect(debug.getByText(labels.completed, { exact: true })).toBeVisible()
      await expect(input).toHaveValue(invalid)
    }
    await input.fill(JSON.stringify({ [LONG_NAME]: { receipt: LONG_VALUE }, amount: 8 }))
    await expect(input).toHaveAttribute('aria-invalid', 'false')
    await expect(debug.getByText(labels.error, { exact: true })).toBeHidden()
    await start.click()
    await expect(
      debug
        .locator('.variable-item')
        .filter({ has: page.getByText('amount', { exact: true }) })
        .locator('.variable-value')
    ).toHaveText('8')

    const sider = page.locator(`.${model}-designer-right-sider`)
    const measurements = []
    for (const width of [1440, 768, 390, 320]) {
      await page.setViewportSize({ width, height: 900 })
      const expand = page.getByRole('button', { name: labels.expand, exact: true })
      await expect
        .poll(
          async () =>
            (await expand.isVisible()) || (await sider.getAttribute('aria-hidden')) === 'false'
        )
        .toBe(true)
      if (await expand.isVisible()) await expand.click()
      await expect(sider).toHaveAttribute('aria-hidden', 'false')
      await result.scrollIntoViewIfNeeded()
      const measure = () =>
        result.evaluate((element) => {
          const row = element.getBoundingClientRect()
          const viewer = element.closest('.variables-viewer')!
          const children = [...element.children]
          return {
            width: row.width,
            insideViewport: row.left >= -1 && row.right <= innerWidth + 1,
            fits: [element, viewer, ...children].every(
              (item) => item.scrollWidth <= item.clientWidth + 1
            ),
            valueWidth: children[1].getBoundingClientRect().width,
            stacked:
              children[1].getBoundingClientRect().top >= children[0].getBoundingClientRect().bottom,
          }
        })
      await expect
        .poll(async () => {
          const m = await measure()
          return m.width > 150 && m.insideViewport && m.fits && m.valueWidth > 120 && m.stacked
        })
        .toBe(true)
      measurements.push({ viewportWidth: width, ...(await measure()) })
      await test.info().attach(`debug-variables-${width}`, {
        body: await page.screenshot(),
        contentType: 'image/png',
      })
    }
    await test.info().attach('debug-input-measurements', {
      body: JSON.stringify({ measurements, errors: errors.map((e) => e.message), writes }),
      contentType: 'application/json',
    })
    expect(writes).toEqual([])
    await assertNoPageErrors(errors)
  })
}
