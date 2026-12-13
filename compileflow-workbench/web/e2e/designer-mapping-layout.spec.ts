import { expect, test, type Locator, type Page } from '@playwright/test'

import { assertNoPageErrors, exportDesignerXml, trackErrors } from './journey-helpers'

type Model = 'tbbpm' | 'bpmn'

const LONG_NAME = 'customerEligibilityAndRegionalMarketingPromotionSettlementReconciliationResult'
const INITIAL_NAMES = ['firstArg', 'argumentToRename', 'lastArg']
const LABELS = {
  zh: {
    importXml: '导入 XML',
    imported: 'XML 已导入',
    searchButton: '搜索节点（Ctrl+F）',
    search: '搜索节点',
    parameter: '方法形参名',
    earlier: '提前对此输入求值',
    later: '延后对此输入求值',
    delete: /^删除 /,
    expand: '展开属性面板',
    dark: '切换到深色模式',
    save: /^保存(?:\s*\*)?$/,
    saved: '已保存',
  },
  en: {
    importXml: 'Import XML',
    imported: 'XML imported',
    searchButton: 'Search nodes (Ctrl+F)',
    search: 'Search nodes',
    parameter: 'Method parameter name',
    earlier: 'Evaluate input earlier',
    later: 'Evaluate input later',
    delete: /^Delete /,
    expand: 'Expand properties panel',
    dark: 'Switch to dark mode',
    save: /^Save(?:\s*\*)?$/,
    saved: 'Saved',
  },
} as const

type Labels = (typeof LABELS)[keyof typeof LABELS]

function fixture(model: Model) {
  const prefix = model === 'bpmn' ? 'cf:' : ''
  const mappings = INITIAL_NAMES.map(
    (name) => `<${prefix}input target="${name}" dataType="java.lang.String" source="payload"/>`
  ).join('')
  const implementation =
    model === 'tbbpm'
      ? 'type="class" class="example.OrderService" method="execute"'
      : 'type="bean" bean="orderService" class="example.OrderService" method="execute"'
  const action = `<${prefix}action ${implementation}>${mappings}</${prefix}action>`
  const variable = `<${prefix}var name="payload" dataType="java.lang.String" inOutType="param"/>`
  return model === 'tbbpm'
    ? `<bpm code="mapping.layout" name="Mapping layout">${variable}<start id="start"><transition to="task"/></start><autoTask id="task" name="Order service">${action}<transition to="end"/></autoTask><end id="end"/></bpm>`
    : `<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:cf="http://www.compileflow.org" targetNamespace="urn:mapping:layout"><bpmn:process id="mapping.layout" name="Mapping layout" isExecutable="true"><bpmn:extensionElements>${variable}</bpmn:extensionElements><bpmn:startEvent id="start"/><bpmn:serviceTask id="task" name="Order service"><bpmn:extensionElements>${action}</bpmn:extensionElements></bpmn:serviceTask><bpmn:endEvent id="end"/><bpmn:sequenceFlow id="enter" sourceRef="start" targetRef="task"/><bpmn:sequenceFlow id="leave" sourceRef="task" targetRef="end"/></bpmn:process></bpmn:definitions>`
}

async function selectTask(page: Page, labels: Labels) {
  await page.getByRole('button', { name: labels.searchButton, exact: true }).click()
  const search = page.getByRole('dialog').filter({ hasText: labels.search })
  await search.getByRole('searchbox', { name: labels.search, exact: true }).fill('task')
  await search
    .locator('.node-search-result-item')
    .filter({ has: page.locator('.node-search-meta-code').filter({ hasText: /^task$/ }) })
    .click()
  await expect(search).toBeHidden()
}

async function openFixture(page: Page, model: Model, labels: Labels) {
  await page.goto(`/build/designer?modelType=${model}&source=new`)
  await expect(page).toHaveURL(/processId=/)
  await expect(page.locator('.x6-graph')).toBeVisible()
  const chooser = page.waitForEvent('filechooser')
  await page.locator('.header-more-btn').click()
  await page.getByText(labels.importXml, { exact: true }).click()
  await (
    await chooser
  ).setFiles({
    name: `mapping-layout.${model === 'tbbpm' ? 'bpm' : 'bpmn'}`,
    mimeType: 'application/xml',
    buffer: Buffer.from(fixture(model)),
  })
  await expect(
    page.locator('.ant-message-notice').filter({ hasText: labels.imported })
  ).toBeVisible()
  await selectTask(page, labels)
}

function mappingCard(panel: Locator, name: string, labels: Labels) {
  return panel.getByRole('group', {
    name: `${labels.parameter} · ${name}`,
    exact: true,
  })
}

async function expectMappingOrder(panel: Locator, labels: Labels, names: string[]) {
  await expect
    .poll(() =>
      panel
        .getByRole('textbox', { name: labels.parameter, exact: true })
        .evaluateAll((fields) => fields.map((field) => (field as HTMLInputElement).value))
    )
    .toEqual(names)
}

async function expectActionButtonsInside(header: Locator) {
  await header.scrollIntoViewIfNeeded()
  const buttons = header.getByRole('button')
  await expect(buttons).toHaveCount(3)
  for (const button of await buttons.all()) {
    await expect
      .poll(() =>
        button.evaluate((element) => {
          const rect = element.getBoundingClientRect()
          const content = element.closest('.right-panel-content')!.getBoundingClientRect()
          const card = element.closest('.action-mapping-card')!.getBoundingClientRect()
          const inside = (outer: DOMRect) =>
            rect.left >= outer.left - 1 &&
            rect.right <= outer.right + 1 &&
            rect.top >= outer.top - 1 &&
            rect.bottom <= outer.bottom + 1
          const hit = document.elementFromPoint(
            rect.left + rect.width / 2,
            rect.top + rect.height / 2
          )
          return {
            withinCard: inside(card),
            withinPanel: inside(content),
            withinViewport: inside(new DOMRect(0, 0, innerWidth, innerHeight)),
            hit: hit === element || (hit !== null && element.contains(hit)),
          }
        })
      )
      .toEqual({ withinCard: true, withinPanel: true, withinViewport: true, hit: true })
  }
}

async function expectMappingLayout(page: Page, panel: Locator, labels: Labels, width: number) {
  await page.setViewportSize({ width, height: 900 })
  // Wait for the compact-mode collapse at 390px. The inspector stays open at 320px.
  if (width === 390) {
    await page.getByRole('button', { name: labels.expand, exact: true }).click()
  }
  const card = mappingCard(panel, LONG_NAME, labels)
  const header = card.locator('.action-mapping-card-header')
  await expectActionButtonsInside(header)
  for (const container of [panel.locator('.right-panel-content'), card, header]) {
    await expect
      .poll(() => container.evaluate((element) => element.scrollWidth <= element.clientWidth + 1))
      .toBe(true)
  }
  await expect(card.getByRole('textbox', { name: labels.parameter, exact: true })).toHaveValue(
    LONG_NAME
  )
}

async function exportedMappings(page: Page) {
  return page.evaluate(
    (source) => {
      const document = new DOMParser().parseFromString(source, 'application/xml')
      if (document.querySelector('parsererror')) throw new Error('Export was not valid XML')
      const task = [...document.getElementsByTagName('*')].find(
        (element) => element.getAttribute('id') === 'task'
      )
      if (!task) throw new Error('Exported task is missing')
      return [...task.getElementsByTagName('*')]
        .filter((element) => element.localName === 'input')
        .map((element) => ({
          name: element.getAttribute('target'),
          source: element.getAttribute('source'),
          type: element.getAttribute('dataType'),
        }))
    },
    await exportDesignerXml(page)
  )
}

async function expectExportedOrder(page: Page, names: string[]) {
  expect(await exportedMappings(page)).toEqual(
    names.map((name) => ({ name, source: 'payload', type: 'java.lang.String' }))
  )
}

for (const [model, language] of [
  ['tbbpm', 'zh'],
  ['bpmn', 'en'],
] as const) {
  test(`${model} ${language}: long method parameters stay operable and retain mapping order`, async ({
    page,
  }) => {
    test.setTimeout(90_000)
    const labels = LABELS[language]
    const errors = trackErrors(page)
    const writes: string[] = []
    await page.route(
      (url) => url.pathname.startsWith('/api/'),
      async (route) => {
        if (route.request().method() !== 'GET') writes.push(route.request().method())
        await route.fulfill({ status: 503, contentType: 'application/json', body: '{}' })
      }
    )
    await page.addInitScript((lang) => {
      localStorage.setItem('compileflow:language', lang)
      if (!localStorage.getItem('compileflow:theme')) {
        localStorage.setItem('compileflow:theme', 'light')
      }
    }, language)
    await page.setViewportSize({ width: 1440, height: 900 })
    await openFixture(page, model, labels)
    const panel = page.locator(`.${model}-designer-right-sider`)
    await expectMappingOrder(panel, labels, INITIAL_NAMES)
    await mappingCard(panel, 'argumentToRename', labels)
      .getByRole('textbox', { name: labels.parameter, exact: true })
      .fill(LONG_NAME)
    const renamed = ['firstArg', LONG_NAME, 'lastArg']
    await expectMappingOrder(panel, labels, renamed)

    for (const theme of ['light', 'dark'] as const) {
      await page.setViewportSize({ width: 1440, height: 900 })
      if (theme === 'dark')
        await page.getByRole('button', { name: labels.dark, exact: true }).click()
      await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
      for (const width of [1440, 390, 320]) {
        await expectMappingLayout(page, panel, labels, width)
        await test.info().attach(`method-parameters-${theme}-${width}`, {
          body: await page.screenshot(),
          contentType: 'image/png',
        })
      }
    }

    const longCard = mappingCard(panel, LONG_NAME, labels)
    await longCard.getByRole('button', { name: labels.later, exact: true }).click()
    await expectMappingOrder(panel, labels, ['firstArg', 'lastArg', LONG_NAME])
    await expectExportedOrder(page, ['firstArg', 'lastArg', LONG_NAME])
    await longCard.getByRole('button', { name: labels.earlier, exact: true }).click()
    await expectMappingOrder(panel, labels, renamed)
    await mappingCard(panel, 'lastArg', labels).getByRole('button', { name: labels.delete }).click()
    const remaining = ['firstArg', LONG_NAME]
    await expectMappingOrder(panel, labels, remaining)
    await expectExportedOrder(page, remaining)

    await page.setViewportSize({ width: 1440, height: 900 })
    await page.getByRole('button', { name: labels.save }).click()
    await expect(page.getByRole('button', { name: labels.saved, exact: true })).toBeVisible()
    await page.reload()
    await expect(page.locator('.x6-graph')).toBeVisible()
    await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
    await selectTask(page, labels)
    await expectMappingOrder(panel, labels, remaining)
    await expectExportedOrder(page, remaining)
    await test.info().attach('mapping-layout-runtime', {
      body: JSON.stringify(
        { writes, rawPageErrors: errors.map((error) => error.message) },
        null,
        2
      ),
      contentType: 'application/json',
    })
    expect(writes).toEqual([])
    await assertNoPageErrors(errors)
  })
}
