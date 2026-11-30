import { expect, type Locator, type Page, test } from '@playwright/test'

import { assertNoPageErrors, exportDesignerXml, shot, trackErrors } from './journey-helpers'

const NAME = 'reviewed_default'
const VALUE = 'review & <tag> "quotes" \'apostrophe\''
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

for (const model of ['tbbpm', 'bpmn'] as const) {
  test(`${model} variable defaults distinguish absent, empty, literal and cleared values after reload`, async ({
    page,
  }) => {
    test.setTimeout(120_000)
    const errors = trackErrors(page)
    await page.goto(`/build/designer?source=new&modelType=${model}`)
    await page.waitForURL((url) => url.searchParams.get('source') === 'workspaceProcess')
    await expect(page.locator('.x6-graph')).toBeVisible()

    let { variables, editor } = await openVariableEditor(page, true)
    await editor.getByRole('textbox', { name: '变量名', exact: true }).fill(NAME)
    await editor
      .getByRole('textbox', { name: '数据类型（Java 类名）', exact: true })
      .fill('java.lang.String')
    await editor.getByRole('textbox', { name: '描述', exact: true }).fill(DESCRIPTION)
    await expect(editor.getByRole('switch', { name: '配置默认值', exact: true })).not.toBeChecked()
    await expect(
      editor.getByRole('textbox', { name: '按声明数据类型解析的字面量', exact: true })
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
      editor.getByRole('textbox', { name: '按声明数据类型解析的字面量', exact: true })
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
      editor.getByRole('textbox', { name: '按声明数据类型解析的字面量', exact: true })
    ).toHaveValue('')
    await editor
      .getByRole('textbox', { name: '按声明数据类型解析的字面量', exact: true })
      .fill(VALUE)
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
      editor.getByRole('textbox', { name: '按声明数据类型解析的字面量', exact: true })
    ).toHaveValue(VALUE)
    await shot(page, `${model}-variable-default-literal`)
    await editor.getByRole('switch', { name: '配置默认值', exact: true }).click()
    await expect(editor.getByRole('switch', { name: '配置默认值', exact: true })).not.toBeChecked()
    await expect(
      editor.getByRole('textbox', { name: '按声明数据类型解析的字面量', exact: true })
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
      editor.getByRole('textbox', { name: '按声明数据类型解析的字面量', exact: true })
    ).toBeDisabled()
    await expect(
      editor.getByRole('textbox', { name: '按声明数据类型解析的字面量', exact: true })
    ).toHaveValue('')
    await editor.getByRole('button', { name: /取\s*消/ }).click()
    await variables.getByRole('button', { name: /关\s*闭/ }).click()
    await assertNoPageErrors(errors)
  })
}
