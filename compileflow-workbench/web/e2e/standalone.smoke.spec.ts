import { readFile } from 'node:fs/promises'

import { expect, test } from '@playwright/test'

import { exportDesignerXml } from './journey-helpers'

test('all Learn examples can be inspected without requesting a Server', async ({ page }) => {
  const apiRequests: string[] = []
  const errors: string[] = []
  page.on('request', (request) => {
    if (/\/(?:api|health)(?:\/|$)/.test(new URL(request.url()).pathname)) {
      apiRequests.push(request.url())
    }
  })
  page.on('pageerror', (error) => errors.push(error.message))
  await page.goto('/workbench/#/learn/examples')
  await expect(page.getByRole('heading', { name: '示例库' })).toBeVisible()
  const ids = [
    'learn.bpmn.branch-selection',
    'learn.tbbpm.greeting',
    'learn.bpmn.routing',
    'learn.tbbpm.parallel',
    'learn.bpmn.script-task',
  ]
  await expect(page.locator('main article')).toHaveCount(ids.length)
  for (const id of ids) {
    await page.goto('/workbench/#/learn/examples/' + id)
    await page.getByRole('tab', { name: '浏览器模拟' }).click()
    await page
      .getByRole('tabpanel', { name: '浏览器模拟' })
      .getByRole('button', { name: /打开设计器|在设计器中打开/ })
      .click()
    await page.getByTestId('designer-tab-visual').click()
    await expect(page.locator('.x6-graph')).toBeVisible()
    await expect(page.locator('.x6-node').first()).toBeVisible()
    await expect(page).toHaveURL(/#\/build\/designer/)
    await page.getByTestId('designer-tab-xml').click()
    await expect(page.locator('.monaco-editor').first()).toBeVisible()
  }
  for (const path of [
    '/workbench/#/operate/processes',
    '/workbench/#/operate/durable-runs',
    '/workbench/#/build/designer?modelType=bpmn&source=operateProcessCode&processCode=example',
  ]) {
    await page.goto(path)
    await expect(page.getByText('此功能需要 Workbench Server', { exact: true })).toBeVisible()
    await expect(page.getByRole('button', { name: '打开本地工作空间' })).toBeVisible()
  }
  await page.getByRole('button', { name: '打开本地工作空间' }).click()
  await expect(page).toHaveURL(/#\/build$/)
  expect(apiRequests).toEqual([])
  expect(errors).toEqual([])
})

test('the standalone tutorial completes both branches, then saves and restores its draft', async ({
  page,
  browser,
}) => {
  const apiRequests: string[] = []
  const errors: string[] = []
  page.on('request', (request) => {
    if (/\/(?:api|health)(?:\/|$)/.test(new URL(request.url()).pathname)) {
      apiRequests.push(request.url())
    }
  })
  page.on('pageerror', (error) => errors.push(error.message))
  await page.goto('/workbench/#/learn')
  await page.getByRole('button', { name: /体验浏览器模拟/ }).click()
  await expect(page).toHaveURL(/learn\.bpmn\.branch-selection/)
  await page
    .getByRole('button', { name: /在设计器中打开/ })
    .first()
    .click()
  await expect(page.locator('.x6-graph')).toBeVisible()
  await page.getByText('调试', { exact: true }).click()
  const debuggerPanel = page.locator('.flow-debugger-panel')
  await expect(debuggerPanel).toBeVisible()
  const variables = debuggerPanel.locator('.debugger-vars-textarea')
  for (const amount of [150, 50]) {
    await variables.fill(JSON.stringify({ amount }))
    await debuggerPanel.getByRole('button', { name: /开\s*始/ }).click()
    await expect(debuggerPanel.getByText('已完成', { exact: true })).toBeVisible()
    await expect(debuggerPanel.getByText('已暂停', { exact: true })).toHaveCount(0)
    await debuggerPanel.getByRole('button', { name: /重\s*置/ }).click()
  }
  const name = 'Standalone branch selection backup'
  await page.getByRole('button', { name: '重命名流程' }).click()
  const input = page.getByRole('searchbox', { name: '重命名流程' })
  await input.fill(name)
  await input.press('Enter')
  await page.locator('.header-save-btn').click()
  await expect(page.locator('.header-save-btn')).toHaveText('已保存')
  await page.reload()
  await expect(page.locator('.flow-name-display')).toHaveText(name)
  const xml = await exportDesignerXml(page)
  expect(xml).toContain('highValue')
  expect(xml).toContain('standardValue')

  await page.goto('/workbench/#/build')
  const [download] = await Promise.all([
    page.waitForEvent('download'),
    page.getByRole('button', { name: '全部导出' }).click(),
  ])
  const backup = await readFile((await download.path())!)
  expect(JSON.parse(backup.toString()).processes).toEqual(
    expect.arrayContaining([expect.objectContaining({ name })])
  )

  const restore = await browser.newContext({ locale: 'zh-CN' })
  try {
    const restoredPage = await restore.newPage()
    await restoredPage.goto(new URL('/workbench/#/build', page.url()).href)
    await restoredPage.locator('input[type="file"]').setInputFiles({
      name: 'workbench-backup.json',
      mimeType: 'application/json',
      buffer: backup,
    })
    await expect(restoredPage.locator('li').filter({ hasText: name })).toBeVisible()
    await restoredPage
      .locator('li')
      .filter({ hasText: name })
      .getByRole('button', { name: '打开' })
      .click()
    await expect(restoredPage.locator('.x6-graph')).toBeVisible()
    await expect(restoredPage.locator('.flow-name-display')).toHaveText(name)
  } finally {
    await restore.close()
  }
  expect(apiRequests).toEqual([])
  expect(errors).toEqual([])
})

test('XML remains editable during a delayed Monaco download and upgrades without losing text', async ({
  page,
}) => {
  const errors: string[] = []
  const apiRequests: string[] = []
  page.on('pageerror', (error) => errors.push(error.message))
  page.on('request', (request) => {
    if (/\/(?:api|health)(?:\/|$)/.test(new URL(request.url()).pathname))
      apiRequests.push(request.url())
  })
  let release!: () => void
  const gate = new Promise<void>((resolve) => {
    release = resolve
  })
  let requested = false
  await page.route('**/assets/js/configureMonacoLocal-*.js', async (route) => {
    requested = true
    await gate
    await route.continue()
  })

  try {
    await page.goto('/workbench/#/learn/examples/learn.bpmn.branch-selection')
    await page
      .getByRole('button', { name: /在设计器中打开/ })
      .first()
      .click()
    await expect(page.locator('.x6-graph')).toBeVisible()
    await page.getByTestId('designer-tab-xml').hover()
    expect(requested).toBe(false)
    await page.getByTestId('designer-tab-xml').click()
    const plain = page.getByTestId('plain-code-editor')
    await expect(plain).toBeVisible({ timeout: 3000 })
    await expect.poll(() => requested).toBe(true)
    const edited = (await plain.inputValue()) + '\n<!-- slow connection edit -->'
    await plain.fill(edited)
    await plain.evaluate((element: HTMLTextAreaElement) => {
      element.setSelectionRange(4, 10, 'backward')
    })
    await expect(plain).toBeFocused()
    await expect(page.locator('.monaco-editor')).toHaveCount(0)
    release()

    const upgrade = page.getByRole('button', { name: '切换到增强编辑器' })
    await expect(upgrade).toBeVisible({ timeout: 60_000 })
    await expect(plain).toBeFocused()
    await expect(plain).toHaveValue(edited)
    await upgrade.click()
    await expect(page.locator('.monaco-editor').first()).toBeVisible()
    await expect
      .poll(() =>
        page.evaluate(() => {
          const { monaco } = globalThis as typeof globalThis & {
            monaco?: {
              editor: {
                getEditors(): readonly {
                  getValue(): string
                  getSelection(): {
                    startLineNumber: number
                    startColumn: number
                    endLineNumber: number
                    endColumn: number
                    positionLineNumber: number
                    positionColumn: number
                  } | null
                  getModel(): {
                    getOffsetAt(position: { lineNumber: number; column: number }): number
                  } | null
                }[]
              }
            }
          }
          const editor = monaco?.editor.getEditors()[0]
          const selection = editor?.getSelection()
          const model = editor?.getModel()
          return {
            value: editor?.getValue(),
            start:
              selection && model
                ? model.getOffsetAt({
                    lineNumber: selection.startLineNumber,
                    column: selection.startColumn,
                  })
                : null,
            active:
              selection && model
                ? model.getOffsetAt({
                    lineNumber: selection.positionLineNumber,
                    column: selection.positionColumn,
                  })
                : null,
            end:
              selection && model
                ? model.getOffsetAt({
                    lineNumber: selection.endLineNumber,
                    column: selection.endColumn,
                  })
                : null,
          }
        })
      )
      .toEqual({ value: edited, start: 4, end: 10, active: 4 })
    expect(errors).toEqual([])
    expect(apiRequests).toEqual([])
  } finally {
    release()
  }
})

test('XML remains editable if Monaco cannot be downloaded', async ({ page }) => {
  await page.route('**/assets/js/configureMonacoLocal-*.js', (route) => route.abort('failed'))
  await page.goto('/workbench/#/learn/examples/learn.bpmn.branch-selection')
  await page
    .getByRole('button', { name: /在设计器中打开/ })
    .first()
    .click()
  await expect(page.locator('.x6-graph')).toBeVisible()
  await page.getByTestId('designer-tab-xml').click()
  await expect(page.getByText('增强编辑器暂不可用，可继续编辑文本。')).toBeVisible()
  const plain = page.getByTestId('plain-code-editor')
  const changed = (await plain.inputValue()) + '\n<!-- fallback -->'
  await plain.fill(changed)
  await expect(plain).toHaveValue(changed)
  await expect(page.getByRole('button', { name: '应用到画布' })).toBeEnabled()
})
