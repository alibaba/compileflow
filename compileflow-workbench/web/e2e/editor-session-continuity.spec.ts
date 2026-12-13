import { expect, test, type Locator, type Page } from '@playwright/test'

import { replaceMonacoText } from './monaco-test-helpers'

const LOAD_TIMEOUT = 60_000

test.setTimeout(120_000)
test.use({ viewport: { width: 1440, height: 1000 } })

async function openStarter(page: Page) {
  await page.goto('/build')
  await page.getByRole('button', { name: '使用 TBBPM 入门模板' }).click()
  await expect(page.locator('.x6-graph')).toBeVisible({ timeout: LOAD_TIMEOUT })
}

async function readEditor(editor: Locator) {
  return editor.evaluate((element) => {
    const { monaco } = globalThis as typeof globalThis & {
      monaco?: {
        editor: {
          getEditors(): readonly {
            getDomNode(): HTMLElement | null
            getId(): string
            getValue(): string
            getModel(): { id: string } | null
            getSelection(): {
              startLineNumber: number
              startColumn: number
              endLineNumber: number
              endColumn: number
            } | null
          }[]
        }
      }
    }
    const instance = monaco?.editor
      .getEditors()
      .find((candidate) => candidate.getDomNode() === element)
    if (!instance) throw new Error('The mounted Monaco editor is unavailable')
    const selection = instance.getSelection()
    return {
      id: instance.getId(),
      model: instance.getModel()?.id,
      value: instance.getValue(),
      selection: selection && {
        startLineNumber: selection.startLineNumber,
        startColumn: selection.startColumn,
        endLineNumber: selection.endLineNumber,
        endColumn: selection.endColumn,
      },
    }
  })
}

async function undoEditor(editor: Locator) {
  const input = editor.locator('textarea.inputarea, .native-edit-context').first()
  await input.focus()
  const shortcut = await editor.evaluate(() =>
    navigator.userAgent.includes('Macintosh') ? 'Meta+Z' : 'Control+Z'
  )
  await input.press(shortcut)
}

test('keyboard dock toggles keep focus on the requested panel', async ({ page }) => {
  await openStarter(page)

  for (const [side, close, open] of [
    ['left', '收起节点面板', '展开节点面板'],
    ['right', '收起属性面板', '展开属性面板'],
  ] as const) {
    await page.getByRole('button', { name: close, exact: true }).focus()
    await page.keyboard.press('Enter')
    await expect(page.getByRole('button', { name: open, exact: true })).toBeFocused()
    await expect(page.locator(`#studio-dock-${side}`)).toHaveAttribute('inert', '')

    await page.keyboard.press('Enter')
    const dock = page.locator(`#studio-dock-${side}`)
    await expect(dock).toBeFocused()
    await page.keyboard.press('Tab')
    await expect
      .poll(() => dock.evaluate((element) => element.contains(document.activeElement)))
      .toBe(true)
  }
})

test('view switches preserve the XML draft, selection and undo without loading it in Visual first', async ({
  page,
}) => {
  await openStarter(page)
  await expect(page.locator('.xml-code-editor-panel')).toHaveCount(0)
  await page.getByTestId('designer-tab-xml').click()
  const editor = page.locator('.xml-code-editor-panel .monaco-editor')
  await expect(editor).toBeVisible({ timeout: LOAD_TIMEOUT })
  const baseline = await readEditor(editor)
  await replaceMonacoText(editor, baseline.value.replace('Start', 'UndoProbe'))
  await page.keyboard.press('Shift+ArrowLeft')
  const changed = await readEditor(editor)
  expect(changed.value).toContain('UndoProbe')
  const handle = await editor.elementHandle()

  await page.getByTestId('designer-tab-visual').click()
  await expect(page.locator('.unified-designer-xml-pane')).toHaveAttribute('aria-hidden', 'true')
  await expect(editor).toBeHidden()
  expect(await handle!.evaluate((element) => element.isConnected)).toBe(true)
  await editor
    .locator('textarea.inputarea, .native-edit-context')
    .first()
    .evaluate((element) => {
      const input = element as HTMLElement
      input.focus()
    })
  expect(await editor.evaluate((element) => element.contains(document.activeElement))).toBe(false)

  await page.getByTestId('designer-tab-xml').click()
  await expect(editor).toBeVisible({ timeout: LOAD_TIMEOUT })
  expect(await readEditor(editor)).toEqual(changed)
  await undoEditor(editor)
  await expect.poll(async () => (await readEditor(editor)).value).toBe(baseline.value)
})

test('switching documents releases the old XML session and cannot undo into another document', async ({
  page,
}) => {
  await openStarter(page)
  const firstName = await page.locator('.flow-name-text').innerText()
  await page.getByTestId('designer-tab-xml').click()
  const editor = page.locator('.xml-code-editor-panel .monaco-editor')
  await expect(editor).toBeVisible({ timeout: LOAD_TIMEOUT })
  const first = await readEditor(editor)
  const firstHandle = await editor.elementHandle()

  await page.getByRole('button', { name: /^(返回工作区|返回构建)$/ }).click()
  await page.getByRole('button', { name: '使用 TBBPM 问候示例' }).click()
  await expect(page.locator('.x6-graph')).toBeVisible({ timeout: LOAD_TIMEOUT })
  expect(await firstHandle!.evaluate((element) => element.isConnected)).toBe(false)
  await page.getByTestId('designer-tab-xml').click()
  await expect(editor).toBeVisible({ timeout: LOAD_TIMEOUT })
  const second = await readEditor(editor)
  expect(second.model).not.toBe(first.model)
  await replaceMonacoText(editor, second.value + '\n<!-- Second document edit -->')
  await undoEditor(editor)
  await expect.poll(async () => (await readEditor(editor)).value).toBe(second.value)
  const secondHandle = await editor.elementHandle()

  await page.locator('.document-session-open').filter({ hasText: firstName }).click()
  await expect(page.locator('.flow-name-text')).toHaveText(firstName)
  await page.getByTestId('designer-tab-xml').click()
  await expect(editor).toBeVisible({ timeout: LOAD_TIMEOUT })
  const reopened = await readEditor(editor)
  expect(reopened.model).not.toBe(second.model)
  expect(reopened.value).toBe(first.value)
  expect(await secondHandle!.evaluate((element) => element.isConnected)).toBe(false)
  await undoEditor(editor)
  await expect.poll(async () => (await readEditor(editor)).value).toBe(first.value)
})
