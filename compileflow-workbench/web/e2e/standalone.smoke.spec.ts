import { readFile } from 'node:fs/promises'

import { expect, test } from '@playwright/test'

import { assertNoPageErrors, exportDesignerXml, trackErrors } from './journey-helpers'
import { replaceMonacoText } from './monaco-test-helpers'

test('browser simulation does not invent Effect success or contact a Server', async ({ page }) => {
  const apiRequests: string[] = []
  const errors: string[] = []
  page.on('request', (request) => {
    if (/\/(?:api|health)(?:\/|$)/.test(new URL(request.url()).pathname))
      apiRequests.push(request.url())
  })
  page.on('pageerror', (error) => errors.push(error.message))
  const xml = `<bpm code="review.effect" name="Effect preview">
    <start id="start" g="40,60,32,32"><transition to="charge"/></start>
    <autoTask id="charge" name="Charge" g="150,45,160,70">
      <action type="bean" bean="chargeService" method="charge" execution="effect">
        <effectPolicy recovery="manual" maxAttempts="1"/>
      </action>
      <transition to="end"/>
    </autoTask>
    <end id="end" g="370,60,32,32"/>
  </bpm>`
  await page.goto('/workbench/#/build/designer?source=new&modelType=tbbpm')
  await expect(page.locator('.x6-graph')).toBeVisible()
  await page.getByRole('button', { name: '更多操作', exact: true }).click()
  const chooser = page.waitForEvent('filechooser')
  await page.getByRole('menuitem', { name: '导入 XML', exact: false }).click()
  await (
    await chooser
  ).setFiles({
    name: 'effect-preview.bpm',
    mimeType: 'application/xml',
    buffer: Buffer.from(xml),
  })
  await expect(page.locator('.x6-node')).toHaveCount(3)
  await page.getByRole('button', { name: '调试流程', exact: true }).click()
  const panel = page.locator('.flow-debugger-panel')
  await panel.getByRole('button', { name: /开\s*始$/ }).click()
  await expect(panel.getByText('错误', { exact: true })).toBeVisible()
  await panel.getByRole('button', { name: /模拟日志/ }).click()
  await expect(
    panel.getByRole('cell', {
      name: '错误：节点 charge 配置了变量映射、调用策略或 Effect，超出浏览器模拟范围。请在支持这些能力的服务器上验证。',
      exact: true,
    })
  ).toBeVisible()
  await expect(panel.getByText('已完成', { exact: true })).toHaveCount(0)
  await expect(panel.getByText(/charge_result/)).toHaveCount(0)
  expect(apiRequests).toEqual([])
  expect(errors).toEqual([])
})

test('standalone starts on ordinary HTTP without secure-context UUID support', async ({
  page,
  baseURL,
}) => {
  if (!baseURL) throw new Error('The standalone static server URL is required')
  const errors: string[] = []
  const apiRequests: string[] = []
  page.on('pageerror', (error) => errors.push(error.message))
  page.on('request', (request) => {
    if (/\/(?:api|health)(?:\/|$)/.test(new URL(request.url()).pathname))
      apiRequests.push(request.url())
  })

  // Serve production files at a non-loopback HTTP origin, without changing browser APIs.
  // Localhost's secure-context exception must not hide startup dependencies.
  await page.route('http://workbench-http.invalid/**', async (route) => {
    const url = new URL(route.request().url())
    const response = await route.fetch({ url: new URL(url.pathname + url.search, baseURL).href })
    await route.fulfill({ response })
  })
  await page.goto('http://workbench-http.invalid/workbench/#/')
  await expect(page.locator('main')).toBeVisible()
  expect(
    await page.evaluate(() => ({
      secure: isSecureContext,
      randomUUID: typeof crypto.randomUUID,
    }))
  ).toEqual({ secure: false, randomUUID: 'undefined' })

  await page.goto('http://workbench-http.invalid/workbench/#/learn/examples')
  await expect(page.getByRole('heading', { name: '示例库' })).toBeVisible()
  await expect(page.locator('main article')).toHaveCount(5)
  await page.goto('http://workbench-http.invalid/workbench/#/build')
  await expect(page.locator('main')).toBeVisible()
  await expect(page.getByRole('button', { name: '全部导出' })).toBeVisible()
  expect(apiRequests).toEqual([])
  expect(errors).toEqual([])
})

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
  await page
    .locator('.designer-header')
    .getByRole('button', { name: '调试流程', exact: true })
    .click()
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
      .getByRole('button', { name: `打开 ${name}`, exact: true })
      .click()
    await expect(restoredPage.locator('.x6-graph')).toBeVisible()
    await expect(restoredPage.locator('.flow-name-display')).toHaveText(name)
  } finally {
    await restore.close()
  }
  expect(apiRequests).toEqual([])
  expect(errors).toEqual([])
})

test('standalone editor keeps business names readable and preserves canvas space on a laptop', async ({
  page,
}) => {
  const apiRequests: string[] = []
  page.on('request', (request) => {
    if (/\/(?:api|health)(?:\/|$)/.test(new URL(request.url()).pathname))
      apiRequests.push(request.url())
  })
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto(
    '/workbench/#/build/designer?modelType=tbbpm&source=example&exampleId=learn.tbbpm.parallel'
  )
  const graph = page.locator('.x6-graph-scroller')
  await expect(page.locator('.x6-node')).toHaveCount(6)
  await expect(page.locator('.x6-edge')).toHaveCount(6)
  await expect.poll(async () => (await graph.boundingBox())!.width).toBeGreaterThanOrEqual(820)
  const label = page.locator('.tbbpm-node-scripttask .node-label').first()
  await expect
    .poll(() =>
      label.evaluate(
        (el) => el.scrollHeight <= el.clientHeight + 1 && el.scrollWidth <= el.clientWidth + 1
      )
    )
    .toBe(true)
  await page.setViewportSize({ width: 1024, height: 768 })
  await expect.poll(async () => (await graph.boundingBox())!.width).toBeGreaterThanOrEqual(584)
  await expect(page.locator('.tbbpm-designer-right-sider')).toHaveAttribute('aria-hidden', 'true')
  await page.getByRole('button', { name: '展开属性面板' }).click()
  await expect(page.locator('.tbbpm-designer-left-sider')).toHaveAttribute('aria-hidden', 'true')
  await expect.poll(async () => (await graph.boundingBox())!.width).toBeGreaterThanOrEqual(584)
  const focus = page.getByRole('button', { name: '专注', exact: true })
  await focus.click()
  await expect(focus).toHaveAttribute('aria-pressed', 'true')
  await expect.poll(async () => (await graph.boundingBox())!.width).toBeGreaterThanOrEqual(1020)
  await focus.click()
  await expect(page.locator('.tbbpm-designer-right-sider')).toHaveAttribute('aria-hidden', 'false')
  await expect(page.locator('.tbbpm-designer-left-sider')).toHaveAttribute('aria-hidden', 'true')
  expect(apiRequests).toEqual([])
})

test('remembered maximum dock widths preserve canvas budget and focus across screen changes', async ({
  page,
}) => {
  await page.addInitScript(() => {
    localStorage.setItem('compileflow:studio-dock-widths:left', '320')
    localStorage.setItem('compileflow:studio-dock-widths:right', '440')
  })
  await page.setViewportSize({ width: 1201, height: 800 })
  await page.goto(
    '/workbench/#/build/designer?modelType=tbbpm&source=example&exampleId=learn.tbbpm.parallel'
  )
  await expect(page.locator('.x6-node')).toHaveCount(6)
  const canvas = page.locator('.x6-graph-scroller')
  await expect.poll(async () => (await canvas.boundingBox())!.width).toBeGreaterThanOrEqual(660)
  await page.setViewportSize({ width: 1024, height: 768 })
  await page.getByRole('button', { name: '展开属性面板' }).click()
  const handle = page.locator('.studio-dock-resize--right')
  const sider = page.locator('.tbbpm-designer-right-sider')
  await expect(handle).toBeVisible()
  const previous = Number(await handle.getAttribute('aria-valuenow'))
  await handle.focus()
  await handle.press('ArrowRight')
  await expect(handle).toHaveAttribute('aria-valuenow', String(previous - 16))
  await expect.poll(async () => Math.round((await sider.boundingBox())!.width)).toBe(previous - 16)
  const focus = page.getByRole('button', { name: '专注', exact: true })
  await focus.click()
  await expect(focus).toHaveAttribute('aria-pressed', 'true')
  await page.setViewportSize({ width: 390, height: 844 })
  await expect.poll(async () => (await canvas.boundingBox())!.width).toBeGreaterThanOrEqual(389)
  await page.setViewportSize({ width: 1440, height: 900 })
  await expect(focus).toHaveAttribute('aria-pressed', 'true')
  await expect.poll(async () => (await canvas.boundingBox())!.width).toBeGreaterThanOrEqual(1438)
  await focus.click()
  await expect(sider).toHaveAttribute('aria-hidden', 'false')
})

test('outline search uses the visible localized node type', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto(
    '/workbench/#/build/designer?modelType=tbbpm&source=example&exampleId=learn.tbbpm.parallel'
  )
  await expect(page.locator('.x6-node')).toHaveCount(6)
  await page
    .locator('.studio-explorer-tabs')
    .getByRole('button', { name: '大纲', exact: true })
    .click()
  const outline = page.locator('.studio-outline')
  const search = outline.getByRole('textbox')
  for (const [query, count] of [
    ['脚本任务', 2],
    ['scriptTask', 2],
    ['Left calculation', 1],
  ] as const) {
    await search.fill(query)
    await expect(outline.locator('li')).toHaveCount(count)
  }
})

test('failed on-demand language request retains the usable locale and committed preference', async ({
  page,
}) => {
  // Use a fresh browser page with only English loaded, then fail the next JS request.
  await page.addInitScript(() => localStorage.setItem('compileflow:language', 'en'))
  await page.goto('/workbench/')
  await expect(
    page.getByRole('heading', { name: /Workflows that evolve with your business/ })
  ).toBeVisible()
  let blocked = 0
  await page.route('**/assets/js/*.js', async (route) => {
    if (/^index-[\w-]+\.js$/.test(new URL(route.request().url()).pathname.split('/').pop() ?? '')) {
      blocked++
      await route.abort('failed')
    } else await route.continue()
  })
  await page.getByRole('button', { name: 'Switch to Chinese' }).click()
  await expect(
    page.getByRole('alert').filter({ hasText: 'Could not load the selected language' })
  ).toBeVisible()
  expect(blocked).toBeGreaterThan(0)
  await expect(page.locator('html')).toHaveAttribute('lang', 'en')
  await expect(
    page.getByRole('heading', { name: /Workflows that evolve with your business/ })
  ).toBeVisible()
  expect(await page.evaluate(() => localStorage.getItem('compileflow:language'))).toBe('en')
})

test('successful language switching commits the locale and survives a reload', async ({ page }) => {
  await page.addInitScript(() => {
    if (!localStorage.getItem('compileflow:language'))
      localStorage.setItem('compileflow:language', 'en')
  })
  await page.goto('/workbench/')
  await expect(
    page.getByRole('heading', { name: /Workflows that evolve with your business/ })
  ).toBeVisible()
  await page.getByRole('button', { name: 'Switch to Chinese' }).click()
  await expect(page.locator('html')).toHaveAttribute('lang', 'zh-CN')
  await expect
    .poll(() => page.evaluate(() => localStorage.getItem('compileflow:language')))
    .toBe('zh')
  await page.reload()
  await expect(page.locator('html')).toHaveAttribute('lang', 'zh-CN')
  await expect(page.getByRole('heading', { name: /流程随业务而变/ })).toBeVisible()
  await expect(page.getByRole('main')).not.toContainText(/QLExpress/i)
  await expect(page.getByText('并行分支与汇聚', { exact: true })).toBeVisible()
  await expect(page.getByRole('link', { name: '开始设计' })).toBeVisible()
  await expect(page.getByRole('link', { name: '发布与运行', exact: true })).toHaveCount(0)
  await expect(page.locator('[data-flow-preview="ready"]')).toBeVisible()
})

test('XML validation and debug use the edited document and reveal their panels', async ({
  page,
}) => {
  const errors = trackErrors(page)
  await page.goto(
    '/workbench/#/build/designer?modelType=tbbpm&source=example&exampleId=learn.tbbpm.greeting'
  )
  await expect(page.locator('.x6-graph')).toBeVisible()
  const header = page.locator('.designer-header')
  const passed = page
    .locator('.ant-message-success')
    .filter({ hasText: '本地模型检查通过；发布仍需通过服务器预检' })
  await page.getByTestId('designer-tab-xml').click()
  const editor = page.locator('.xml-code-editor-panel .monaco-editor')
  const invalidXml = '<bpm code="review.xml.commands"><unfinished'
  await replaceMonacoText(editor, invalidXml)
  await header.getByRole('button', { name: '验证流程', exact: true }).click()

  await expect(page.getByText('XML 解析错误', { exact: true })).toBeVisible()
  await expect(passed).toHaveCount(0)
  await expect(page.locator('.unified-designer-canvas-pane')).toHaveAttribute('aria-hidden', 'true')
  expect(await exportDesignerXml(page)).toBe(invalidXml)

  const checkedXml =
    '<bpm code="review.xml.commands"><start id="checked-start" name="Checked XML" g="40,60,32,32"><transition to="checked-end"/></start><end id="checked-end" g="220,60,32,32"/></bpm>'
  await replaceMonacoText(editor, checkedXml)
  await Promise.all([
    expect(passed).toBeVisible(),
    header.getByRole('button', { name: '验证流程', exact: true }).click(),
  ])
  await expect(page.locator('.unified-designer-body')).toHaveClass(/unified-designer-body--split/)
  await expect(page.locator('.unified-designer-canvas-pane')).toHaveAttribute(
    'aria-hidden',
    'false'
  )
  await expect(page.getByText('流程验证', { exact: true })).toBeVisible()
  await expect(page.locator('.x6-node')).toHaveCount(2)
  await expect(page.getByRole('button', { name: '应用到画布', exact: true })).toBeDisabled()
  expect(await exportDesignerXml(page)).toContain('id="checked-start"')

  await page.getByTestId('designer-tab-xml').click()
  const debugXml =
    '<bpm code="review.xml.commands"><start id="debug-start" name="Debugged XML" g="40,60,32,32"><transition to="debug-end"/></start><end id="debug-end" g="220,60,32,32"/></bpm>'
  await replaceMonacoText(editor, debugXml)
  await header.getByRole('button', { name: '调试流程', exact: true }).click()
  await expect(page.locator('.unified-designer-body')).toHaveClass(/unified-designer-body--split/)
  await expect(page.locator('.unified-designer-canvas-pane')).toHaveAttribute(
    'aria-hidden',
    'false'
  )
  const debuggerPanel = page.locator('.flow-debugger-panel')
  await expect(debuggerPanel).toBeVisible()
  await expect(page.getByRole('button', { name: '应用到画布', exact: true })).toBeDisabled()
  const applied = await exportDesignerXml(page)
  expect(applied).toContain('id="debug-start"')
  expect(applied).not.toContain('id="checked-start"')
  await debuggerPanel.getByRole('button', { name: /开\s*始$/ }).click()
  await expect(debuggerPanel.getByText('已完成', { exact: true })).toBeVisible()
  await assertNoPageErrors(errors)
})

test('keyboard save commits focused XML and property drafts and survives reload', async ({
  page,
}) => {
  const errors = trackErrors(page)
  await page.goto('/workbench/#/build/designer?source=new&modelType=tbbpm')
  await expect(page.locator('.x6-graph')).toBeVisible()
  await expect(page).toHaveURL(/processId=/)
  await page.getByTestId('designer-tab-xml').click()
  const editor = page.locator('.xml-code-editor-panel .monaco-editor')
  const xml =
    '<bpm code="review.keyboard.save"><start id="keyboard-start" name="Keyboard XML" g="40,60,32,32"><transition to="keyboard-end"/></start><end id="keyboard-end" g="220,60,32,32"/></bpm>'
  await replaceMonacoText(editor, xml)
  await expect(page.getByRole('button', { name: '应用到画布', exact: true })).toBeEnabled()
  await expect(editor.locator('textarea.inputarea:focus, .native-edit-context:focus')).toBeFocused()

  await page.keyboard.press('ControlOrMeta+S')

  await expect(page.locator('.header-save-btn')).toHaveText('已保存')
  await expect(page.getByRole('button', { name: '应用到画布', exact: true })).toBeDisabled()
  await page.reload()
  await page.getByTestId('designer-tab-visual').click()
  await expect(page.locator('.x6-graph')).toBeVisible()
  await expect(page.locator('.x6-node')).toHaveCount(2)
  const persistedXml = await exportDesignerXml(page)
  expect(persistedXml).toContain('id="keyboard-start"')
  expect(persistedXml).toContain('name="Keyboard XML"')
  expect(persistedXml).toContain('id="keyboard-end"')

  const name = 'Keyboard committed property'
  await page.getByRole('button', { name: '重命名流程', exact: true }).click()
  const input = page.getByRole('searchbox', { name: '重命名流程', exact: true })
  await input.fill(name)
  await expect(input).toBeFocused()
  await input.press('ControlOrMeta+S')
  await expect(page.locator('.header-save-btn')).toHaveText('已保存')
  await expect(page.locator('.flow-name-display')).toHaveText(name)
  await page.reload()
  await expect(page.locator('.flow-name-display')).toHaveText(name)
  expect(await exportDesignerXml(page)).toContain('id="keyboard-start"')
  await assertNoPageErrors(errors)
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

test('connecting nodes loads its form on intent, supports cancellation and retries in place', async ({
  page,
}) => {
  const errors: string[] = []
  page.on('pageerror', (error) => errors.push(error.message))
  let requests = 0
  let release!: () => void
  const pending = new Promise<void>((resolve) => {
    release = resolve
  })
  await page.route(/\/assets\/js\/CreateConnectionForm-[\w-]+\.js(?:\?.*)?$/, async (route) => {
    requests++
    if (requests === 1) {
      await pending
      await route.abort('internetdisconnected')
    } else await route.continue()
  })
  await page.goto(
    '/workbench/#/build/designer?modelType=tbbpm&source=example&exampleId=learn.tbbpm.greeting'
  )
  const edges = page.locator('.x6-edge')
  await expect(edges).toHaveCount(2)
  expect(requests).toBe(0)
  const connect = page.getByRole('button', { name: '连接节点（也可用键盘）' })
  const dialog = page.getByRole('dialog', { name: '创建连接' })
  const create = dialog.getByRole('button', { name: /创\s*建/ })
  await connect.focus()
  await expect.poll(() => requests).toBe(1)
  await connect.press('Enter')
  await expect(dialog).toBeVisible()
  await expect(create).toBeDisabled()
  await page.keyboard.press('Escape')
  await expect(dialog).toBeHidden()
  await expect(connect).toBeFocused()
  await connect.press('Enter')
  await expect(dialog).toBeVisible()
  release()
  await dialog.getByRole('button', { name: /重\s*试/ }).click()
  await expect(dialog.getByRole('combobox')).toHaveCount(2)
  expect(requests).toBe(2)
  for (const [index, value] of ['Start', 'End'].entries()) {
    const input = dialog.getByRole('combobox').nth(index)
    const label = `${value} · ${value.toLowerCase()}`
    await input.fill(value)
    // Filtering can render the option before keyboard navigation highlights it.
    const optionId = await page.getByRole('option', { name: label, exact: true }).getAttribute('id')
    if (!optionId) throw new Error(`Missing option ID for ${label}`)
    await expect(input).toHaveAttribute('aria-activedescendant', optionId)
    await input.press('Enter')
    await expect(input).toHaveAttribute('aria-expanded', 'false')
    await expect(dialog).toContainText(label)
  }
  await create.click()
  await expect(dialog).toBeHidden()
  await expect(edges).toHaveCount(3)
  await page.getByRole('button', { name: /撤销/ }).click()
  await expect(edges).toHaveCount(2)
  expect(errors).toEqual([])
})
