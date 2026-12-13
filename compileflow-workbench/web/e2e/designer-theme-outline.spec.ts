import { expect, test, type Locator, type Page } from '@playwright/test'

import { replaceMonacoText } from './monaco-test-helpers'

test.use({ viewport: { width: 1440, height: 900 } })

test.beforeEach(async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('compileflow:theme', 'dark'))
})

async function readEditorState(editor: Locator) {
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
      editorId: instance.getId(),
      modelId: instance.getModel()?.id,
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

async function expectThemeSwitchToPreserveEditor(page: Page, editor: Locator) {
  await expect(editor).toHaveClass(/\bvs-dark\b/)
  await expect(editor).toHaveCSS('background-color', 'rgb(30, 30, 30)')
  const before = await readEditorState(editor)
  expect(before.modelId).toBeTruthy()

  await page.getByRole('button', { name: /切换到浅色模式|Switch to light mode/i }).click()
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'light')
  await expect(editor).not.toHaveClass(/\bvs-dark\b/)
  await expect(editor).toHaveCSS('background-color', 'rgb(255, 255, 254)')
  expect(await readEditorState(editor)).toEqual(before)

  await page.getByRole('button', { name: /切换到深色模式|Switch to dark mode/i }).click()
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
  await expect(editor).toHaveClass(/\bvs-dark\b/)
  await expect(editor).toHaveCSS('background-color', 'rgb(30, 30, 30)')
  expect(await readEditorState(editor)).toEqual(before)
}

test('XML editor follows the application theme without replacing its draft or model', async ({
  page,
}) => {
  await page.goto('/build/designer?modelType=tbbpm&source=template&templateId=tpl-2')
  await expect(page.locator('.tbbpm-node-scripttask').first()).toBeVisible()
  await page.getByTestId('designer-tab-xml').click()
  const editor = page.locator('.xml-code-editor-panel .monaco-editor')
  const draft =
    '<bpm code="theme.audit" name="Unapplied theme draft"><start id="start" g="80,80,32,32"/></bpm>'
  await replaceMonacoText(editor, draft)
  await expectThemeSwitchToPreserveEditor(page, editor)
})

test('script editor follows the application theme without replacing its source or model', async ({
  page,
}) => {
  await page.goto('/build/designer?modelType=tbbpm&source=template&templateId=tpl-2')
  await page.locator('.tbbpm-node-scripttask').first().click()
  const editor = page.locator('.tbbpm-designer-right-sider .monaco-editor')
  await replaceMonacoText(editor, 'message = "Theme change keeps this script";')
  await expectThemeSwitchToPreserveEditor(page, editor)
})

test('outline pagination starts each new page at the first visible result', async ({ page }) => {
  await page.goto('/build/designer?modelType=tbbpm&source=new')
  await expect(page.locator('.x6-graph')).toBeVisible()
  const children = Array.from({ length: 123 }, (_, index) => {
    const tag = index === 0 ? 'start' : index === 122 ? 'end' : 'scriptTask'
    const action =
      tag === 'scriptTask' ? '<action type="script" language="java"><code>1</code></action>' : ''
    const transition = index === 122 ? '' : `<transition to="task${index + 1}"/>`
    return `<${tag} id="task${index}" name="Task ${index}" g="${60 + (index % 10) * 180},${220 + Math.floor(index / 10) * 90},140,48">${action}${transition}</${tag}>`
  }).join('')
  const xml = `<bpm code="outline.pagination" name="Outline pagination"><start id="start" g="20,30,32,32"><transition to="outer"/></start><subBpm id="outer" name="Review scope" g="180,20,220,120">${children}<transition to="end"/></subBpm><end id="end" g="600,40,32,32"/></bpm>`
  const chooser = page.waitForEvent('filechooser')
  await page.locator('.header-more-btn').click()
  await page.getByText(/^(导入 XML|Import XML)$/).click()
  await (
    await chooser
  ).setFiles({
    name: 'outline-pagination.bpm',
    mimeType: 'application/xml',
    buffer: Buffer.from(xml),
  })
  await expect(page.locator('.x6-node')).toHaveCount(126)
  await page
    .locator('.studio-explorer-tabs')
    .getByRole('button', { name: /^(大纲|Outline)$/ })
    .click()
  const outline = page.locator('.studio-outline')
  await expect(outline.locator('li')).toHaveCount(100)
  await outline.evaluate((element) => element.scrollTo({ top: element.scrollHeight }))
  expect(await outline.evaluate((element) => element.scrollTop)).toBeGreaterThan(0)

  await outline.getByRole('button', { name: /^(下一页|Next page)$/ }).click()
  await expect(outline.locator('li')).toHaveCount(26)
  await expect.poll(() => outline.evaluate((element) => element.scrollTop)).toBe(0)
  await expect(outline.locator('li').first()).toContainText('Task 98')
  await expect(outline.locator('li').first()).toBeInViewport({ ratio: 1 })

  await outline.getByRole('button', { name: /^(上一页|Previous page)$/ }).click()
  await expect(outline.locator('li')).toHaveCount(100)
  await expect.poll(() => outline.evaluate((element) => element.scrollTop)).toBe(0)
  await expect(outline.locator('li').first()).toBeInViewport({ ratio: 1 })
})
