import { expect, type Locator, type Page, test } from '@playwright/test'

import { assertNoPageErrors, exportDesignerXml, shot, trackErrors } from './journey-helpers'

const NAME = 'reviewed_default'
const VALUE = 'review & <tag> "quotes" \'apostrophe\'\n第二行\twith a tab\nThird line'
const DESCRIPTION = 'Default value reviewed & persisted'

async function openVariableEditor(page: Page, create = false) {
  await page.getByRole('button', { name: '变量管理', exact: true }).click()
  const variables = page.getByRole('dialog', { name: '流程变量', exact: true })
  await expect(variables).toBeVisible()
  await expect(variables).not.toHaveClass(/ant-zoom-(?:appear|enter)/)
  if (create) {
    await variables.getByRole('button', { name: /添加变量/ }).click()
  } else {
    await variables
      .getByRole('row')
      .filter({ hasText: NAME })
      .getByRole('button', { name: '编辑', exact: true })
      .click()
  }
  const editor = page.getByRole('dialog', { name: create ? '添加变量' : '编辑变量', exact: true })
  await expect(editor).toBeVisible()
  await expect(editor).not.toHaveClass(/ant-zoom-(?:appear|enter)/)
  return { variables, editor }
}

async function changeDirection(editor: Locator, value: 'param' | 'return' | 'inner') {
  const input = editor.getByRole('combobox', { name: '方向', exact: true })
  await input.click()
  const listId = await input.getAttribute('aria-controls')
  expect(listId).toBeTruthy()
  const dropdown = editor
    .page()
    .locator('.ant-select-dropdown')
    .filter({
      has: editor.page().locator(`[id="${listId}"]`),
    })
  await expect(dropdown).toBeVisible()
  await expect(dropdown).not.toHaveClass(/ant-slide-up-(?:appear|enter)/)
  await dropdown
    .locator('.ant-select-item-option-content')
    .filter({ hasText: new RegExp(`^${value} `) })
    .click()
  await expect(dropdown).toBeHidden()
}

async function persistVariable(page: Page, variables: Locator, editor: Locator) {
  await editor.getByRole('button', { name: /保\s*存/ }).click()
  await expect(editor).toBeHidden()
  await variables.getByRole('button', { name: /关\s*闭/ }).click()
  await expect(variables).toBeHidden()
  const before = await exportDesignerXml(page)
  await page.getByRole('button', { name: /^(保存(?:\s*\*)?|已保存)$/ }).click()
  await expect(page.getByRole('button', { name: '已保存', exact: true })).toBeVisible()
  await page.reload()
  await expect(page.locator('.x6-graph')).toBeVisible()
  const after = await exportDesignerXml(page)
  expect(after).toBe(before)
  return page.evaluate(
    ({ xml, name }) => {
      const document = new DOMParser().parseFromString(xml, 'text/xml')
      const variable = Array.from(document.getElementsByTagName('*')).find(
        (element) => element.localName === 'var' && element.getAttribute('name') === name
      )
      if (!variable) throw new Error('Saved variable is missing from exported XML')
      return {
        type: variable.getAttribute('dataType'),
        direction: variable.getAttribute('inOutType'),
        defaultValue: variable.getAttribute('defaultValue'),
        description: variable.getAttribute('description'),
      }
    },
    { xml: after, name: NAME }
  )
}

async function verifyMobileDefaultSwitch(page: Page, editor: Locator) {
  const toggle = editor.getByRole('switch', { name: '配置默认值', exact: true })
  await toggle.scrollIntoViewIfNeeded()
  const box = await toggle.boundingBox()
  if (!box) throw new Error('Default value switch is not visible')
  expect(box.width).toBeGreaterThan(box.height)

  let checked = true
  for (const [dx, dy] of [
    [-21, -21],
    [21, -21],
    [-21, 21],
    [21, 21],
  ]) {
    await toggle.scrollIntoViewIfNeeded()
    const target = await toggle.boundingBox()
    if (!target) throw new Error('Default value switch is not visible')
    await page.mouse.click(target.x + target.width / 2 + dx, target.y + target.height / 2 + dy)
    checked = !checked
    await expect(toggle).toHaveAttribute('aria-checked', String(checked))
  }
  await toggle.focus()
  for (const key of ['Space', 'Enter']) {
    await page.keyboard.press(key)
    checked = !checked
    await expect(toggle).toHaveAttribute('aria-checked', String(checked))
  }
}

for (const model of ['tbbpm', 'bpmn'] as const) {
  test(`${model} variable defaults preserve absent, empty, multiline and cleared values after reload`, async ({
    page,
  }) => {
    test.setTimeout(120_000)
    const errors = trackErrors(page)
    await page.setViewportSize({ width: 1440, height: 900 })
    await page.goto(`/build/designer?source=new&modelType=${model}`)
    await page.waitForURL((url) => url.searchParams.get('source') === 'workspaceProcess')
    await expect(page.locator('.x6-graph')).toBeVisible()

    let { variables, editor } = await openVariableEditor(page, true)
    await editor.getByRole('textbox', { name: '变量名', exact: true }).fill(NAME)
    await editor
      .getByRole('textbox', { name: '数据类型（Java 类型）', exact: true })
      .fill('java.lang.String')
    await editor.getByRole('textbox', { name: '说明', exact: true }).fill(DESCRIPTION)
    await expect(editor.getByRole('switch', { name: '配置默认值', exact: true })).not.toBeChecked()
    await expect(
      editor.getByRole('textbox', { name: '与所选 Java 类型匹配的字面量', exact: true })
    ).toBeDisabled()
    expect(await persistVariable(page, variables, editor)).toEqual({
      type: 'java.lang.String',
      direction: 'param',
      defaultValue: null,
      description: DESCRIPTION,
    })

    ;({ variables, editor } = await openVariableEditor(page))
    await editor.getByRole('switch', { name: '配置默认值', exact: true }).click()
    await expect(editor.getByRole('switch', { name: '配置默认值', exact: true })).toBeChecked()
    await expect(
      editor.getByRole('textbox', { name: '与所选 Java 类型匹配的字面量', exact: true })
    ).toHaveValue('')
    await changeDirection(editor, 'return')
    expect(await persistVariable(page, variables, editor)).toEqual({
      type: 'java.lang.String',
      direction: 'return',
      defaultValue: '',
      description: DESCRIPTION,
    })

    ;({ variables, editor } = await openVariableEditor(page))
    await expect(editor.getByRole('switch', { name: '配置默认值', exact: true })).toBeChecked()
    await expect(
      editor.getByRole('textbox', { name: '与所选 Java 类型匹配的字面量', exact: true })
    ).toHaveValue('')
    await editor
      .getByRole('textbox', { name: '与所选 Java 类型匹配的字面量', exact: true })
      .fill(VALUE)
    const defaultValue = editor.getByRole('textbox', {
      name: '与所选 Java 类型匹配的字面量',
      exact: true,
    })
    for (const width of [390, 320]) {
      await page.setViewportSize({ width, height: 844 })
      await expect(defaultValue).toHaveValue(VALUE)
      await verifyMobileDefaultSwitch(page, editor)
      await defaultValue.click({ position: { x: 2, y: 2 } })
      await expect(editor.getByRole('switch', { name: '配置默认值', exact: true })).toBeChecked()
      await defaultValue.fill(VALUE)
      await expect
        .poll(async () => (await defaultValue.boundingBox())?.width ?? 0)
        .toBeGreaterThan(150)
      await expect
        .poll(() => editor.evaluate((element) => element.scrollWidth <= element.clientWidth + 1))
        .toBe(true)
    }
    await page.setViewportSize({ width: 1440, height: 900 })
    await changeDirection(editor, 'inner')
    expect(await persistVariable(page, variables, editor)).toEqual({
      type: 'java.lang.String',
      direction: 'inner',
      defaultValue: VALUE,
      description: DESCRIPTION,
    })

    ;({ variables, editor } = await openVariableEditor(page))
    await expect(editor.getByRole('switch', { name: '配置默认值', exact: true })).toBeChecked()
    await expect(
      editor.getByRole('textbox', { name: '与所选 Java 类型匹配的字面量', exact: true })
    ).toHaveValue(VALUE)
    await shot(page, `${model}-variable-default-literal`)
    await editor
      .getByRole('textbox', { name: '与所选 Java 类型匹配的字面量', exact: true })
      .fill(VALUE + '\nDiscarded edit')
    await editor.getByRole('button', { name: /取\s*消/ }).click()
    await expect(editor).toBeHidden()
    await variables.getByRole('button', { name: /关\s*闭/ }).click()
    ;({ variables, editor } = await openVariableEditor(page))
    await expect(
      editor.getByRole('textbox', { name: '与所选 Java 类型匹配的字面量', exact: true })
    ).toHaveValue(VALUE)
    await editor.getByRole('switch', { name: '配置默认值', exact: true }).click()
    await expect(editor.getByRole('switch', { name: '配置默认值', exact: true })).not.toBeChecked()
    await expect(
      editor.getByRole('textbox', { name: '与所选 Java 类型匹配的字面量', exact: true })
    ).toBeDisabled()
    await changeDirection(editor, 'param')
    expect(await persistVariable(page, variables, editor)).toEqual({
      type: 'java.lang.String',
      direction: 'param',
      defaultValue: null,
      description: DESCRIPTION,
    })

    ;({ variables, editor } = await openVariableEditor(page))
    await expect(editor.getByRole('switch', { name: '配置默认值', exact: true })).not.toBeChecked()
    await expect(
      editor.getByRole('textbox', { name: '与所选 Java 类型匹配的字面量', exact: true })
    ).toBeDisabled()
    await expect(
      editor.getByRole('textbox', { name: '与所选 Java 类型匹配的字面量', exact: true })
    ).toHaveValue('')
    await editor.getByRole('button', { name: /取\s*消/ }).click()
    await variables.getByRole('button', { name: /关\s*闭/ }).click()
    await assertNoPageErrors(errors)
  })
}

test('variables remain readable and editable when switching from desktop table to mobile list', async ({
  page,
}, testInfo) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/build/designer?modelType=tbbpm&source=template&templateId=tpl-2')
  await expect(page.locator('.x6-graph')).toBeVisible()
  await page.getByRole('button', { name: '变量管理', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '流程变量', exact: true })
  const desktopRow = dialog
    .getByRole('row')
    .filter({ has: page.getByText('name', { exact: true }) })
  await expect(desktopRow).toContainText('java.lang.String')
  await expect(desktopRow).toContainText('World')

  await page.setViewportSize({ width: 390, height: 844 })
  const list = dialog.getByRole('list', { name: '流程变量', exact: true })
  await expect(list).toBeVisible()
  await expect(dialog.locator('.ant-table')).toHaveCount(0)
  const item = list.getByRole('listitem').filter({ has: page.getByText('name', { exact: true }) })
  await expect(item.getByText('java.lang.String', { exact: true })).toBeVisible()
  await expect(item.getByText('World', { exact: true })).toBeVisible()
  await expect(item.getByText('Name to greet', { exact: true })).toBeVisible()
  await expect(item.getByText('入参', { exact: true })).toBeVisible()
  await expect(item.getByRole('button', { name: '编辑', exact: true })).toBeVisible()
  await expect(item.getByRole('button', { name: '删除', exact: true })).toBeVisible()

  await item.getByRole('button', { name: '编辑', exact: true }).click()
  const editor = page.getByRole('dialog', { name: '编辑变量', exact: true })
  await expect(editor.getByRole('textbox', { name: '变量名', exact: true })).toHaveValue('name')
  const description = 'A_long_variable_description_' + 'readable_'.repeat(15)
  await editor.getByRole('textbox', { name: '说明', exact: true }).fill(description)
  await editor.getByRole('button', { name: /^保\s*存$/ }).click()
  await expect(editor).toBeHidden()
  await expect(item.getByText(description, { exact: true })).toBeVisible()
  await expect
    .poll(() =>
      list
        .locator('dd')
        .evaluateAll((fields) =>
          fields.every(
            (field) => field.clientWidth > 0 && field.scrollWidth <= field.clientWidth + 1
          )
        )
    )
    .toBe(true)
  await dialog.screenshot({
    path: testInfo.outputPath('variables-mobile.png'),
    animations: 'disabled',
  })

  await page.setViewportSize({ width: 1440, height: 900 })
  await expect(desktopRow).toContainText(description)
  await expect(desktopRow).toContainText('World')
  await expect(list).toHaveCount(0)
  await dialog.getByRole('button', { name: /关\s*闭/ }).click()
  const xml = await exportDesignerXml(page)
  const variable = await page.evaluate((source) => {
    const doc = new DOMParser().parseFromString(source, 'text/xml')
    const node = [...doc.getElementsByTagName('var')].find((v) => v.getAttribute('name') === 'name')
    return (
      node && {
        description: node.getAttribute('description'),
        defaultValue: node.getAttribute('defaultValue'),
      }
    )
  }, xml)
  expect(variable).toEqual({ description, defaultValue: 'World' })
})
