import { expect, test, type Locator } from '@playwright/test'

import { escapeXml } from '../src/shared/processes/serialization/xmlEscaping'

import { assertNoPageErrors, exportDesignerXml, trackErrors } from './journey-helpers'

const LONG_NAME = 'customerEligibilityAndRegionalMarketingPromotionSettlementReconciliationResult'
const NAMES = [LONG_NAME, 'orderId', 'receiptResult', 'auditTrail']
const JAVA_TYPE =
  'java.util.Map<java.lang.String,java.util.List<com.example.CustomerEligibilityResult>>'

const LABELS = {
  zh: {
    importXml: '导入 XML',
    manager: '变量管理',
    dialog: '流程变量',
    add: '添加变量',
    edit: '编辑',
    editDialog: '编辑变量',
    name: '变量名',
    save: /^保\s*存$/,
    duplicate: '变量名必须唯一',
    cancel: /^取\s*消$/,
    delete: '删除',
    confirmDelete: '删除该变量？',
    confirm: /^确\s*定$/,
    close: '关闭',
    saveFlow: /^保存(?:\s*\*)?$/,
    saved: '已保存',
  },
  en: {
    importXml: 'Import XML',
    manager: 'Variable manager',
    dialog: 'Process variables',
    add: 'Add variable',
    edit: 'Edit',
    editDialog: 'Edit variable',
    name: 'Variable name',
    save: 'Save',
    duplicate: 'Variable names must be unique',
    cancel: 'Cancel',
    delete: 'Delete',
    confirmDelete: 'Delete this variable?',
    confirm: /^OK$/,
    close: 'Close',
    saveFlow: /^Save(?:\s*\*)?$/,
    saved: 'Saved',
  },
} as const

function variableFixture(model: 'tbbpm' | 'bpmn') {
  const variables = NAMES.map(
    (name, index) =>
      `<${model === 'bpmn' ? 'cf:' : ''}var name="${escapeXml(name)}" dataType="${
        index === 0 ? escapeXml(JAVA_TYPE) : 'java.lang.String'
      }" inOutType="param"${index === 0 ? ' defaultValue="null" description="Business eligibility details"' : ''}/>`
  ).join('')
  return model === 'tbbpm'
    ? `<bpm code="variables.review" name="Variable review">${variables}<start id="start"><transition to="end"/></start><end id="end"/></bpm>`
    : `<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:cf="http://www.compileflow.org" targetNamespace="urn:variables:review"><bpmn:process id="variables.review" name="Variable review" isExecutable="true"><bpmn:extensionElements>${variables}</bpmn:extensionElements><bpmn:startEvent id="start"/><bpmn:endEvent id="end"/><bpmn:sequenceFlow id="flow" sourceRef="start" targetRef="end"/></bpmn:process></bpmn:definitions>`
}

async function expectReachableFocus(button: Locator) {
  await expect(button).toBeFocused()
  await expect
    .poll(() =>
      button.evaluate((element) => {
        const rect = element.getBoundingClientRect()
        const hit = document.elementFromPoint(
          rect.left + rect.width / 2,
          rect.top + rect.height / 2
        )
        return (
          rect.top >= 0 &&
          rect.bottom <= innerHeight + 1 &&
          rect.left >= 0 &&
          rect.right <= innerWidth + 1 &&
          (hit === element || (hit !== null && element.contains(hit)))
        )
      })
    )
    .toBe(true)
}

for (const [model, language] of [
  ['tbbpm', 'zh'],
  ['bpmn', 'en'],
] as const) {
  test(`${model} ${language} variable editing, narrow deletion and keyboard continuation`, async ({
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
    await page.addInitScript((lang) => localStorage.setItem('compileflow:language', lang), language)
    await page.setViewportSize({ width: 1440, height: 900 })
    await page.goto(`/build/designer?modelType=${model}&source=new`)
    await expect(page).toHaveURL(/processId=/)
    await expect(page.locator('.x6-graph')).toBeVisible()
    const chooser = page.waitForEvent('filechooser')
    await page.locator('.header-more-btn').click()
    await page.getByText(labels.importXml, { exact: true }).click()
    await (
      await chooser
    ).setFiles({
      name: `variables.${model === 'tbbpm' ? 'bpm' : 'bpmn'}`,
      mimeType: 'application/xml',
      buffer: Buffer.from(variableFixture(model)),
    })
    await page.getByRole('button', { name: labels.manager, exact: true }).click()
    const dialog = page.getByRole('dialog', {
      name: labels.dialog,
      exact: true,
    })
    const add = dialog.getByRole('button', { name: labels.add })
    const row = (name: string) =>
      dialog.locator('tbody tr, .variable-manager-item').filter({
        has: page.getByText(name, { exact: true }),
      })
    const edit = (name: string) => row(name).getByRole('button', { name: labels.edit, exact: true })
    await expect(row(LONG_NAME)).toContainText(JAVA_TYPE)
    await expect(row(LONG_NAME)).toContainText('null')
    await edit('orderId').click()
    const editor = page.getByRole('dialog', {
      name: labels.editDialog,
      exact: true,
    })
    const field = editor.getByRole('textbox', {
      name: labels.name,
      exact: true,
    })
    await expect(field).toHaveValue('orderId')
    await field.fill('auditTrail')
    await editor.getByRole('button', { name: labels.save }).click()
    await expect(editor.getByText(labels.duplicate, { exact: true })).toBeVisible()
    await expect(field).toHaveValue('auditTrail')
    await editor.getByRole('button', { name: labels.cancel }).click()
    await expect(editor).toBeHidden()
    await expect(row('orderId')).toBeVisible()

    async function remove(name: string, next: string | null, width: number) {
      await page.setViewportSize({ width, height: 900 })
      const target = row(name)
      await expect(target).toBeVisible()
      const trigger = target.getByRole('button', { name: labels.delete, exact: true })
      await trigger.focus()
      await trigger.press('Enter')
      const confirmation = page
        .locator('.ant-popconfirm:visible')
        .filter({ hasText: labels.confirmDelete })
        .filter({ has: page.getByText(name, { exact: true }) })
      await expect(confirmation.getByText(name, { exact: true })).toBeVisible()
      await expect
        .poll(() =>
          confirmation.evaluate((element) => {
            const bounds = element.getBoundingClientRect()
            return bounds.left >= -1 && bounds.right <= innerWidth + 1
          })
        )
        .toBe(true)
      await confirmation.getByRole('button', { name: labels.confirm }).click()
      await expect(target).toHaveCount(0)
      await expect(confirmation).toBeHidden()
      await expectReachableFocus(next ? edit(next) : add)
      await expect
        .poll(() => dialog.evaluate((element) => element.scrollWidth <= element.clientWidth + 1))
        .toBe(true)
    }

    await remove('orderId', 'receiptResult', 1440)
    await remove('auditTrail', 'receiptResult', 768)
    await remove(LONG_NAME, 'receiptResult', 390)
    await remove('receiptResult', null, 320)

    await add.press('Enter')
    const create = page.getByRole('dialog', {
      name: labels.add,
      exact: true,
    })
    await expect(create.getByRole('textbox', { name: labels.name, exact: true })).toHaveValue('')
    await create.getByRole('button', { name: labels.cancel }).click()
    await expect(create).toBeHidden()
    await dialog.getByRole('button', { name: labels.close, exact: true }).click()
    await expect(dialog).toBeHidden()
    await page.setViewportSize({ width: 1440, height: 900 })
    await page.getByRole('button', { name: labels.saveFlow }).click()
    await expect(page.getByRole('button', { name: labels.saved, exact: true })).toBeVisible()
    await page.reload()
    await expect(page.locator('.x6-graph')).toBeVisible()
    const xml = await exportDesignerXml(page)
    const names = await page.evaluate((source) => {
      const doc = new DOMParser().parseFromString(source, 'application/xml')
      return [...doc.getElementsByTagName('*')]
        .filter((node) => node.localName === 'var')
        .map((node) => node.getAttribute('name'))
    }, xml)
    expect(names).toEqual([])
    expect(writes).toEqual([])
    await assertNoPageErrors(errors)
  })
}
