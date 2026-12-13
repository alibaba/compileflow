import { expect, test, type Page } from '@playwright/test'

import { exportDesignerXml, shot } from './journey-helpers'

const xmlDraft = '<bpm code="draft"><start id="xml-start" name="XML draft"/></bpm>'

async function editXml(page: Page, xml: string) {
  await page.getByTestId('designer-tab-xml').click()
  await page.locator('.monaco-editor .view-lines').click()
  // Desktop Chrome's emulated user agent uses Windows editor keybindings on this Mac runner.
  const selectAll = await page.evaluate(() =>
    /Macintosh/.test(navigator.userAgent) ? 'Meta+a' : 'Control+a'
  )
  await page.keyboard.press(selectAll)
  await page.keyboard.press('Backspace')
  await expect(page.locator('.monaco-editor .view-lines')).toHaveText('')
  await page.keyboard.insertText(xml)
}

test('export retains unapplied and unfinished XML exactly', async ({ page }) => {
  await page.goto('/build/designer?source=new&modelType=tbbpm')
  await expect(page.locator('.x6-graph')).toBeVisible()
  const unfinishedXml = '<bpm code="draft"><!-- unfinished author input>'
  await editXml(page, unfinishedXml)
  expect(await exportDesignerXml(page)).toBe(unfinishedXml)
  await expect(page.locator('.modified-indicator')).toBeVisible()
  await expect(page.locator('.x6-node')).toHaveCount(0)
})

test('newer canvas changes require an explicit XML conflict decision before saving', async ({
  page,
}) => {
  await page.goto('/build/designer?source=new&modelType=tbbpm')
  await expect(page.locator('.x6-graph')).toBeVisible()
  await editXml(page, xmlDraft)
  await page.getByTestId('designer-tab-visual').click()
  await page.getByRole('button', { name: '点击或拖拽添加节点：结束', exact: true }).focus()
  await page.keyboard.press('Enter')
  await expect(page.locator('.x6-node')).toHaveCount(1)
  await page.getByRole('button', { name: '适应画布', exact: true }).focus()
  await page.keyboard.press('Control+s')
  await expect(page.getByText('XML 与画布均已修改', { exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: '应用到画布', exact: true })).toBeDisabled()
  expect(await exportDesignerXml(page)).toBe(xmlDraft)
  await shot(page, 'xml-canvas-conflict-retains-both-edits')
  await page.getByRole('button', { name: '用 XML 覆盖画布', exact: true }).click()
  await expect(page.getByText('XML 与画布均已修改', { exact: true })).toHaveCount(0)
  await page.getByTestId('designer-tab-visual').click()
  await expect(page.locator('.x6-node')).toHaveCount(1)
  await expect(page.locator('.x6-node')).toContainText('XML draft')
  await page.getByRole('button', { name: '适应画布', exact: true }).focus()
  await page.keyboard.press('Control+s')
  await expect(page.locator('.modified-indicator')).toHaveCount(0)
  await page.reload()
  await expect(page.locator('.x6-node')).toHaveCount(1)
  await expect(page.locator('.x6-node')).toContainText('XML draft')
  await shot(page, 'resolved-xml-conflict-survives-reload')
})
test('keeping the canvas discards only the XML buffer and works on a narrow viewport', async ({
  page,
}) => {
  await page.goto('/build/designer?source=new&modelType=tbbpm')
  await expect(page.locator('.x6-graph')).toBeVisible()
  await editXml(page, xmlDraft)
  await page.getByTestId('designer-tab-visual').click()
  await page.getByRole('button', { name: '点击或拖拽添加节点：结束', exact: true }).focus()
  await page.keyboard.press('Enter')
  await expect(page.locator('.x6-node')).toHaveCount(1)
  await page.getByTestId('designer-tab-xml').click()
  await page.setViewportSize({ width: 390, height: 844 })
  const keepCanvas = page.getByRole('button', { name: '保留画布并放弃 XML 修改', exact: true })
  await expect(keepCanvas).toBeVisible()
  await expect(page.getByRole('button', { name: '用 XML 覆盖画布', exact: true })).toBeVisible()
  await shot(page, 'xml-conflict-mobile-decision')
  await keepCanvas.click()
  await expect(page.getByText('XML 与画布均已修改', { exact: true })).toHaveCount(0)
  await page.getByTestId('designer-tab-visual').click()
  await page.keyboard.press('Control+s')
  await expect(page.locator('.modified-indicator')).toHaveCount(0)
  await page.reload()
  await expect(page.locator('.x6-node')).toHaveCount(1)
  await expect(page.locator('.x6-node')).toContainText('结束')
  expect(await exportDesignerXml(page)).not.toContain('xml-start')
})

test('a recovery copy reveals hidden XML conflicts before preserving the chosen canvas', async ({
  page,
  context,
}) => {
  await page.goto('/build/designer?source=new&modelType=tbbpm')
  await expect(page.locator('.x6-graph')).toBeVisible()
  await expect(page).toHaveURL(/processId=/)
  const editor = await context.newPage()
  await editor.goto(page.url())
  await expect(editor.locator('.x6-graph')).toBeVisible()

  for (const [tab, name] of [
    [page, 'Saved elsewhere'],
    [editor, 'Preserved canvas'],
  ] as const) {
    await tab.getByRole('button', { name: '重命名流程', exact: true }).click()
    const input = tab.getByRole('searchbox', { name: '重命名流程', exact: true })
    await input.fill(name)
    await input.press('Enter')
    await tab.locator('.designer-header').getByRole('button', { name: /^保存/ }).click()
    if (tab === page) {
      await expect(
        tab.locator('.designer-header').getByRole('button', { name: '已保存', exact: true })
      ).toBeVisible()
    }
  }
  await expect(editor.getByText('保存已暂停，当前修改已保留')).toBeVisible()
  await editXml(editor, xmlDraft)
  await editor.getByTestId('designer-tab-visual').click()
  await editor.getByRole('button', { name: '点击或拖拽添加节点：结束', exact: true }).focus()
  await editor.keyboard.press('Enter')
  await editor.getByRole('button', { name: '另存本地副本', exact: true }).click()
  await expect(editor.getByText('XML 与画布均已修改', { exact: true })).toBeVisible()
  expect(await exportDesignerXml(editor)).toBe(xmlDraft)
  await editor.getByRole('button', { name: '保留画布并放弃 XML 修改', exact: true }).click()
  await editor.getByRole('button', { name: '另存本地副本', exact: true }).click()
  await expect(editor.getByText(/已将“Preserved canvas（恢复副本）”保存到本地工作区/)).toBeVisible()
  // Inspect the recovered document through the product, not a Vite source module.
  const workspace = await context.newPage()
  await workspace.goto('/build')
  const recovered = workspace.getByRole('button', {
    name: '打开 Preserved canvas（恢复副本）',
    exact: true,
  })
  await expect(recovered).toHaveCount(1)
  await expect(
    workspace.getByRole('button', { name: '打开 Saved elsewhere', exact: true })
  ).toHaveCount(1)
  await recovered.click()
  await expect(workspace.locator('.x6-node')).toHaveCount(1)
  const recoveredXml = await exportDesignerXml(workspace)
  expect(recoveredXml).toContain('<end')
  expect(recoveredXml).not.toContain('xml-start')
})
