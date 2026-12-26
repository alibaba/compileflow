import { readFile, writeFile } from 'node:fs/promises'

import { expect, type Page, test, type TestInfo } from '@playwright/test'

import { readBackCases, reopenSavedReport, verifyWithJava } from './designer-report-helpers'
import { assertNoPageErrors, exportDesignerXml, trackErrors } from './journey-helpers'
import { replaceMonacoText } from './monaco-test-helpers'

async function previewThreeNodeFlow(page: Page, xml: string) {
  await page.goto('/workbench/#/build/designer?source=new&modelType=tbbpm')
  await expect(page.locator('.x6-graph')).toBeVisible()
  await page.getByRole('button', { name: '更多操作', exact: true }).click()
  const chooser = page.waitForEvent('filechooser')
  await page.getByRole('menuitem', { name: '导入 XML', exact: false }).click()
  await (
    await chooser
  ).setFiles({
    name: 'preview.bpm',
    mimeType: 'application/xml',
    buffer: Buffer.from(xml),
  })
  await expect(page.locator('.x6-node')).toHaveCount(3)
  await page.getByRole('button', { name: '调试流程', exact: true }).click()
  const panel = page.locator('.flow-debugger-panel')
  await panel.getByRole('button', { name: /开\s*始$/ }).click()
  return panel
}

test('browser simulation stops at an unmapped assignment without changing the return variable', async ({
  page,
}) => {
  const panel = await previewThreeNodeFlow(
    page,
    `<bpm code="review.unmapped">
    <var name="total" dataType="int" inOutType="return" defaultValue="0"/>
    <start id="start" g="40,60,32,32"><transition to="compute"/></start>
    <scriptTask id="compute" name="Compute" g="150,45,160,70">
      <action type="script" language="qlexpress"><code>total = 42;</code></action>
      <transition to="end"/>
    </scriptTask>
    <end id="end" g="370,60,32,32"/>
  </bpm>`
  )
  await expect(panel.getByText('错误', { exact: true })).toBeVisible()
  await expect(
    panel.locator('.variable-item').filter({ hasText: 'total' }).locator('.variable-value')
  ).toHaveText('0')
  await panel.getByRole('button', { name: /模拟日志/ }).click()
  await expect(panel.getByRole('cell', { name: /节点 compute .*输出映射写回结果/ })).toBeVisible()
  await expect(panel.getByText('已完成', { exact: true })).toHaveCount(0)
})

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
      <action type="bean" bean="chargeService" class="example.ChargeService" method="charge" execution="effect">
        <effectPolicy recovery="manual" maxAttempts="1"/>
      </action>
      <transition to="end"/>
    </autoTask>
    <end id="end" g="370,60,32,32"/>
  </bpm>`
  const panel = await previewThreeNodeFlow(page, xml)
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
  await page.goto(
    'http://workbench-http.invalid/workbench/#/build/designer?modelType=tbbpm&source=example&exampleId=learn.tbbpm.greeting'
  )
  await page.getByRole('button', { name: '本地 Java' }).click()
  const dialog = page.getByRole('dialog')
  const [file] = await Promise.all([
    page.waitForEvent('download'),
    dialog.getByRole('button', { name: '下载当前 XML' }).click(),
  ])
  const manual = dialog.getByRole('textbox', { name: '复制预检命令' })
  await expect(manual).toHaveValue(/^\.\/cf check TBBPM /)
  expect(await manual.inputValue()).toContain(file.suggestedFilename())
  await manual.focus()
  expect(
    await manual.evaluate(
      (el: HTMLTextAreaElement) => el.selectionEnd - el.selectionStart === el.value.length
    )
  ).toBe(true)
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
  const outputs = new Map([
    ['learn.tbbpm.greeting', 'Hello, World'],
    ['learn.bpmn.routing', 'manual-review'],
    ['learn.bpmn.script-task', 'completed'],
  ])
  for (const id of ids) {
    await page.goto('/workbench/#/learn/examples/' + id)
    const actions = page.getByRole('region', { name: '快捷操作' })
    const [download] = await Promise.all([
      page.waitForEvent('download'),
      actions.getByRole('button', { name: /下\s*载/ }).click(),
    ])
    const filename = download.suggestedFilename()
    const tbbpm = id.startsWith('learn.tbbpm.')
    expect(filename).toBe(`${id}.${tbbpm ? 'bpm' : 'bpmn'}`)
    const xml = await readFile(await download.path(), 'utf8')
    expect(xml).toContain(tbbpm ? `<bpm code="${id}"` : `<process id="${id}"`)
    await page.getByRole('tab', { name: '本地 Java' }).click()
    const guide = page.getByRole('tabpanel', { name: '本地 Java' })
    const args = `${tbbpm ? 'TBBPM' : 'BPMN'} ${id} "$HOME/Downloads/${filename}"`
    await expect(guide.getByRole('region', { name: 'Bash' })).toHaveText([
      `./cf check ${args}`,
      `./cf run ${args}`,
    ])
    await expect(guide.getByRole('heading', { name: '预期输出' })).toBeVisible()
    await page.getByRole('tab', { name: '浏览器模拟' }).click()
    await expect(
      page.getByText(id === 'learn.tbbpm.parallel' ? /浏览器无法模拟并行分支/ : /从默认值开始模拟/)
    ).toBeVisible()
    await page
      .getByRole('tabpanel', { name: '浏览器模拟' })
      .getByRole('button', { name: /打开设计器|在设计器中打开/ })
      .click()
    await page.getByTestId('designer-tab-visual').click()
    await expect(page.locator('.x6-graph')).toBeVisible()
    await expect(page.locator('.x6-node').first()).toBeVisible()
    await expect(page).toHaveURL(/#\/build\/designer/)
    const output = outputs.get(id)
    if (output) {
      await page.getByRole('button', { name: '调试流程', exact: true }).click()
      const panel = page.locator('.flow-debugger-panel')
      await panel.getByRole('button', { name: /开\s*始$/ }).click()
      await expect(panel.getByText('已完成', { exact: true })).toBeVisible()
      await expect(panel.locator('.variable-value').filter({ hasText: output })).toHaveText(
        JSON.stringify(output)
      )
    }
    await page.getByTestId('designer-tab-xml').click()
    await expect(page.locator('.monaco-editor').first()).toBeVisible()
  }
  expect(apiRequests).toEqual([])
  expect(errors).toEqual([])
})

test('Java instructions copy separate commands and show the default result on a small screen', async ({
  page,
  context,
}) => {
  await context.grantPermissions(['clipboard-read', 'clipboard-write'])
  await page.addInitScript(() => localStorage.setItem('compileflow:language', 'en'))
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/workbench/#/learn/examples/learn.tbbpm.greeting')
  await page.getByRole('button', { name: 'Java instructions' }).click()
  const guide = page.getByRole('tabpanel', { name: 'Local Java' })
  await expect(guide.getByText('{"message":"Hello, World"}', { exact: true })).toBeVisible()
  for (const step of ['check', 'run']) {
    await guide.getByRole('button', { name: `Copy ${step} command` }).click()
    await expect
      .poll(() => page.evaluate(() => navigator.clipboard.readText()))
      .toBe(`./cf ${step} TBBPM learn.tbbpm.greeting "$HOME/Downloads/learn.tbbpm.greeting.bpm"`)
  }
  expect(await guide.evaluate((el) => el.scrollWidth <= el.clientWidth)).toBe(true)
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
  const operations = page.getByRole('link', { name: '体验运维', exact: true })
  await expect(operations).toHaveAttribute('href', /#\/operate$/)
  await expect(page.locator('[data-flow-preview="ready"]')).toBeVisible()
  await operations.click()
  await expect(page).toHaveURL('/workbench/#/operate')
  await expect(page.getByRole('heading', { name: '场景演练' })).toBeVisible()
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

for (const recovery of ['retry', 'reload'] as const) {
  test(`standalone route load failure supports explicit ${recovery} at the same URL`, async ({
    page,
  }) => {
    let documents = 0
    let offline = true
    page.on('request', (request) => {
      if (request.resourceType() === 'document') documents++
    })
    await page.route(/\/assets\/js\/Settings-[\w-]+\.js(?:\?.*)?$/, async (route) => {
      if (offline) await route.abort('internetdisconnected')
      else await route.continue()
    })
    const path = '/workbench/#/settings?source=retry'
    await page.goto(path)
    await expect(page.getByText(/刷新可能丢失未保存的更改/)).toBeVisible()
    expect(documents).toBe(1)
    offline = false
    const action = recovery === 'retry' ? /重试/ : /刷新当前页面/
    await page.getByRole('button', { name: action }).click()
    await expect(page.getByRole('heading', { name: /设置/ }).first()).toBeVisible()
    await expect(page).toHaveURL(path)
    expect(documents).toBe(recovery === 'retry' ? 1 : 2)
  })
}

test('navigation keyboard links, mobile drawer focus return and responsive menu ownership remain correct', async ({
  page,
}) => {
  const errors: string[] = []
  page.on('pageerror', (error) => errors.push(error.message))
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/workbench/#/build')
  const nav = page.getByRole('navigation', { name: '主菜单', exact: true })
  await expect(nav).toHaveCount(1)
  await expect(nav.getByRole('link', { name: '构建', exact: true })).toBeVisible()
  await page.evaluate(() => document.fonts.ready)
  await page.evaluate(
    () =>
      new Promise<void>((resolve) =>
        requestAnimationFrame(() => requestAnimationFrame(() => resolve()))
      )
  )
  expect(errors).toEqual([])

  await page.setViewportSize({ width: 390, height: 844 })
  await page.reload()
  await expect(page.getByRole('button', { name: '打开导航菜单', exact: true })).toBeVisible()
  await expect(nav).toHaveCount(0)
  for (const width of [768, 1440]) {
    await page.setViewportSize({ width, height: 900 })
    await expect(nav).toHaveCount(1)
    await page.evaluate(() => document.fonts.ready)
    await page.evaluate(
      () =>
        new Promise<void>((resolve) =>
          requestAnimationFrame(() => requestAnimationFrame(() => resolve()))
        )
    )
  }
  expect(errors).toEqual([])
  await expect(nav.getByRole('link', { name: '构建', exact: true })).toBeVisible()

  await nav.getByRole('link', { name: '首页', exact: true }).focus()
  await page.keyboard.press('ArrowRight')
  const learn = nav.getByRole('link', { name: '学习', exact: true })
  await expect(learn).toBeFocused()
  await page.keyboard.press('Enter')
  await expect(page).toHaveURL(/#\/learn$/)
  await nav.getByRole('link', { name: '构建', exact: true }).focus()
  await page.keyboard.press('Enter')
  await expect(page).toHaveURL(/#\/build$/)

  const logo = page.getByRole('banner').getByRole('link', { name: '返回首页', exact: true })
  await logo.focus()
  await page.setViewportSize({ width: 767, height: 844 })
  const toggle = page.getByRole('button', { name: '打开导航菜单', exact: true })
  await expect(toggle).toBeVisible()
  await expect(logo).toBeFocused()
  await expect(nav).toHaveCount(0)
  await toggle.focus()
  await page.keyboard.press('Space')
  const drawer = page.getByRole('dialog', { name: /CompileFlow 工作台/ })
  await expect(drawer).toHaveCount(1)
  await expect(drawer).toBeVisible()
  await expect(nav).toHaveCount(1)
  await expect
    .poll(() =>
      drawer.evaluate(
        (element) => element.closest('.ant-drawer')?.contains(document.activeElement) ?? false
      )
    )
    .toBe(true)
  await page.keyboard.press('Tab')
  await expect
    .poll(() => drawer.evaluate((element) => element.contains(document.activeElement)))
    .toBe(true)
  const mobileNav = drawer.getByRole('navigation', { name: '主菜单', exact: true })
  for (let step = 0; step < 6; step += 1) {
    if (await mobileNav.evaluate((element) => element.contains(document.activeElement))) break
    await page.keyboard.press('Tab')
  }
  await expect
    .poll(() => mobileNav.evaluate((element) => element.contains(document.activeElement)))
    .toBe(true)
  await page.keyboard.press('Home')
  await expect(mobileNav.getByRole('link', { name: '首页', exact: true })).toBeFocused()
  await page.keyboard.press('ArrowDown')
  await expect(mobileNav.getByRole('link', { name: '学习', exact: true })).toBeFocused()
  await page.keyboard.press('Enter')
  await expect(page).toHaveURL(/#\/learn$/)
  await expect(drawer).toBeHidden()
  await expect(toggle).toBeFocused()

  await page.keyboard.press('Enter')
  await expect(drawer).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(drawer).toBeHidden()
  await expect(toggle).toBeFocused()

  await logo.focus()
  await page.setViewportSize({ width: 768, height: 844 })
  await expect(toggle).toBeHidden()
  await expect(logo).toBeFocused()
  await expect(nav).toHaveCount(1)
  await expect(nav.getByRole('link', { name: '学习', exact: true })).toBeVisible()
  await expect(nav.locator('.ant-menu-item-selected')).toHaveText('学习')
  expect(errors).toEqual([])
})

test('Local Java leaves room for the active document on narrow screens', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('compileflow:language', 'en'))
  await page.setViewportSize({ width: 320, height: 640 })
  await page.goto(
    '/workbench/#/build/designer?source=example&modelType=tbbpm&exampleId=learn.tbbpm.parallel'
  )
  const open = page.getByRole('button', { name: 'Local Java', exact: true })
  await expect(open).toHaveText('Java')
  await expect(open).toHaveAttribute('title', 'Local Java')
  const name = page.locator('.document-session.current .document-session-name')
  await expect.poll(() => name.evaluate((el) => el.clientWidth)).toBeGreaterThanOrEqual(48)
  await open.press('Enter')
  const dialog = page.getByRole('dialog')
  await expect(dialog).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(dialog).toBeHidden()
  await page.setViewportSize({ width: 1024, height: 768 })
  await expect(open).toHaveText('Local Java')
})

const javaScenarios = [
  {
    model: 'tbbpm',
    example: 'learn.tbbpm.greeting',
    foreignCode: 'designer.welcome',
    input: '{"name":"D\'Arcy O\'Connor"}',
    commandInput: '{"name":"D\\u0027Arcy O\\u0027Connor"}',
    node: 'buildGreeting',
    source: 'Hello, ',
    replacement: 'Welcome, ',
    identity: '<bpm code="',
    fileSuffix: /-[a-f0-9]{16}\.bpm$/,
    open: '本地 Java',
    download: '下载当前 XML',
    apply: '应用到画布',
    params: /输入参数/,
    check: '复制预检命令',
    run: '复制运行命令',
    diagnostic: '根据预检错误定位节点',
    locate: '定位节点',
  },
  {
    model: 'bpmn',
    example: 'learn.bpmn.routing',
    foreignCode: 'designer.amount',
    input: '{"amount":50}',
    commandInput: '{"amount":50}',
    node: 'automatic',
    source: '&quot;automatic&quot;',
    replacement: '&quot;approved-in-designer&quot;',
    identity: '<bpmn:process id="',
    fileSuffix: /-[a-f0-9]{16}\.bpmn$/,
    open: 'Local Java',
    download: 'Download current XML',
    apply: 'Apply to canvas',
    params: /Optional JSON/,
    check: 'Copy check command',
    run: 'Copy run command',
    diagnostic: 'Find a node from a failed check',
    locate: 'Locate node',
  },
] as const

for (const scenario of javaScenarios) {
  const { model, example, foreignCode, input, node } = scenario
  test(
    'Designer exports edited ' + model + ' and copies version-specific Java commands',
    async ({ page, context }, testInfo) => {
      if (verifyWithJava) test.setTimeout(600_000)
      const greeting = model === 'tbbpm'
      const errors = trackErrors(page)
      const requests: string[] = []
      page.on('request', (request) => {
        if (/\/(?:api|health)(?:\/|$)/.test(new URL(request.url()).pathname))
          requests.push(request.url())
      })
      await context.grantPermissions(['clipboard-read', 'clipboard-write'])
      if (!greeting)
        await page.addInitScript(() => localStorage.setItem('compileflow:language', 'en'))
      await page.goto(
        '/workbench/#/build/designer?modelType=' + model + '&source=example&exampleId=' + example
      )
      await expect(page.locator('.x6-node').first()).toBeVisible()
      const original = await exportDesignerXml(page)
      expect(original).toContain(scenario.identity)
      const code = original.split(scenario.identity)[1].split('"')[0]
      // Applying XML updates the contents of the local document, which keeps its own code.
      const edited = original
        .split(code)
        .join(foreignCode)
        .replace(scenario.source, scenario.replacement)
      await page.getByTestId('designer-tab-xml').click()
      const editor = page.locator('.xml-code-editor-panel .monaco-editor')
      await replaceMonacoText(editor, edited)
      const open = page.getByRole('button', { name: scenario.open })
      const dialog = page.getByRole('dialog')
      const downloadButton = dialog.getByRole('button', {
        name: scenario.download,
      })
      await open.click()
      await expect(
        dialog.getByText(/当前画布与 XML 草稿不同|Apply or discard the XML edits/)
      ).toBeVisible()
      await expect(downloadButton).toHaveCount(0)
      await page.keyboard.press('Escape')
      await expect(dialog).toBeHidden()
      await page.getByRole('button', { name: scenario.apply }).click()
      await expect(page.getByRole('button', { name: scenario.apply })).toBeDisabled()
      const canonical = await exportDesignerXml(page)
      expect(canonical).toContain(scenario.identity + code + '"')
      expect(canonical).toContain(scenario.replacement)
      if (!greeting) await page.setViewportSize({ width: 390, height: 844 })
      await open.click()
      await expect(dialog.getByText(code)).toBeVisible()
      const command = (step: 'check' | 'run') =>
        dialog.getByRole('button', { name: scenario[step] })
      await expect(command('run')).toHaveCount(0)
      const [download] = await Promise.all([page.waitForEvent('download'), downloadButton.click()])
      const file = download.suggestedFilename()
      expect(file.startsWith('flow-' + code + '-')).toBe(true)
      expect(file).toMatch(scenario.fileSuffix)
      await download.saveAs(testInfo.outputPath(file))
      expect(await readFile(testInfo.outputPath(file), 'utf8')).toBe(canonical)
      const params = dialog.getByRole('textbox', { name: scenario.params })
      const add = dialog.getByRole('button', {
        name: /用本次输入添加用例|Add case from this input/,
      })
      await params.fill('{"undeclared":1}')
      await expect(command('run')).toHaveCount(0)
      await expect(add).toBeDisabled()
      await params.fill(input)
      const commands: string[] = []
      for (const step of ['check', 'run'] as const) {
        await command(step).click()
        const args = model.toUpperCase() + ' ' + code + ' "$HOME/Downloads/' + file + '"'
        const suffix = step === 'check' ? '' : " --input '" + scenario.commandInput + "'"
        const expected = './cf ' + step + ' ' + args + suffix
        await expect.poll(() => page.evaluate(() => navigator.clipboard.readText())).toBe(expected)
        commands.push(await page.evaluate(() => navigator.clipboard.readText()))
      }
      const name = dialog.getByRole('textbox', { name: /用例名称|Case name/ })
      const caseInput = dialog.getByRole('textbox', { name: /用例输入|Case input/ })
      const output = dialog.getByRole('textbox', { name: /完整预期输出|Full expected output/ })
      const confirm = dialog.getByRole('button', { name: /确认预期并添加|Confirm and add/ })
      const downloadCases = dialog.getByRole('button', { name: /下载用例 JSON|Download cases/ })
      const testCommand = dialog.getByRole('button', { name: /复制测试命令|Copy test command/ })
      const expected = greeting
        ? { message: "Welcome, D'Arcy O'Connor" }
        : { route: 'approved-in-designer' }
      const defaults = greeting ? { message: 'Welcome, World' } : { route: 'manual-review' }
      await expect(downloadCases).toHaveCount(0)
      await add.click()
      await expect(caseInput).toHaveValue(input)
      await expect(output).toHaveValue('')
      await name.fill('  custom  ')
      await output.fill('{"k":[{"a":1,"\\u0061":2}]}')
      await confirm.click()
      await expect(output).toHaveAttribute('aria-invalid', 'true')
      await output.fill(JSON.stringify(expected))
      await confirm.click()
      await params.fill('')
      await add.click()
      await expect(caseInput).toHaveValue('{}')
      await name.fill('custom')
      await output.fill(JSON.stringify(defaults))
      await confirm.click()
      await expect(name).toHaveAttribute('aria-invalid', 'true')
      await name.fill('default')
      await confirm.click()
      await expect(testCommand).toHaveCount(0)
      const [cases] = await Promise.all([page.waitForEvent('download'), downloadCases.click()])
      const caseFile = cases.suggestedFilename()
      expect(caseFile.startsWith(file + '.')).toBe(true)
      expect(caseFile).toMatch(/\.[a-f0-9]{16}\.cases\.json$/)
      await cases.saveAs(testInfo.outputPath(caseFile))
      expect(JSON.parse(await readFile(testInfo.outputPath(caseFile), 'utf8'))).toEqual([
        { name: 'custom', input: JSON.parse(input), expected },
        { name: 'default', input: {}, expected: defaults },
      ])
      await testCommand.click()
      await expect
        .poll(() => page.evaluate(() => navigator.clipboard.readText()))
        .toBe(
          './cf test ' +
            model.toUpperCase() +
            ' ' +
            code +
            ' "$HOME/Downloads/' +
            file +
            '" --cases "$HOME/Downloads/' +
            caseFile +
            '"'
        )
      commands.push(await page.evaluate(() => navigator.clipboard.readText()))
      await writeFile(testInfo.outputPath(model + '-commands.txt'), commands.join('\n') + '\n')
      expect(await dialog.evaluate((el) => el.scrollWidth <= el.clientWidth)).toBe(true)
      expect(
        await dialog.locator('.ant-modal-body').evaluate((el) => el.scrollWidth <= el.clientWidth)
      ).toBe(true)
      await expect(page.locator('.ant-message-notice')).toHaveCount(0)
      await page.screenshot({ path: testInfo.outputPath(model + '-guide.png') })
      if (verifyWithJava) {
        await readBackCases(page, testInfo, commands[2], caseFile, 'original')
      }
      await dialog.locator('summary').click()
      const diagnostic = dialog.getByRole('textbox', {
        name: scenario.diagnostic,
      })
      const locate = dialog.getByRole('button', { name: scenario.locate })
      await diagnostic.fill('node=absent')
      await expect(locate).toBeDisabled()
      await diagnostic.fill(
        'RUNTIME_CHECK FAIL CF_RESOURCE_001 node=' + node + ' Check the mapping'
      )
      await locate.click()
      await expect(dialog).toBeHidden()
      await expect(page.locator('.unified-designer-canvas-pane')).toHaveAttribute(
        'aria-hidden',
        'false'
      )
      if (greeting) {
        await expect(page.locator('code').filter({ hasText: /^buildGreeting$/ })).toBeVisible()
        await reimportGreetingCases(page, testInfo, code, canonical, caseFile)
      }
      expect(requests).toEqual([])
      await assertNoPageErrors(errors)
    }
  )
}

async function reimportGreetingCases(
  page: Page,
  info: TestInfo,
  code: string,
  xml: string,
  previous: string
) {
  await page.getByTestId('designer-tab-xml').click()
  const changed = xml.replace('defaultValue="World"', 'defaultValue="CompileFlow"')
  expect(changed).not.toBe(xml)
  await replaceMonacoText(page.locator('.xml-code-editor-panel .monaco-editor'), changed)
  await page.getByRole('button', { name: '应用到画布' }).click()
  await expect(page.getByRole('button', { name: '应用到画布' })).toBeDisabled()
  await page.getByRole('button', { name: '本地 Java' }).click()
  const dialog = page.getByRole('dialog')
  const button = (name: string) => dialog.getByRole('button', { name })
  const save = async (label: string) => {
    const [download] = await Promise.all([page.waitForEvent('download'), button(label).click()])
    const filename = download.suggestedFilename()
    await download.saveAs(info.outputPath('reimport', filename))
    return filename
  }
  const file = await save('下载当前 XML')
  expect(previous.startsWith(file)).toBe(false)
  expect(await readFile(info.outputPath('reimport', file), 'utf8')).toContain(
    'defaultValue="CompileFlow"'
  )
  await expect(button('下载用例 JSON')).toHaveCount(0)
  const append = async () => {
    const [picker] = await Promise.all([
      page.waitForEvent('filechooser'),
      button('导入并追加').click(),
    ])
    await picker.setFiles(info.outputPath(previous))
  }
  await append()
  const rows = dialog.getByRole('listitem')
  await expect(rows).toHaveCount(2)
  await append()
  await expect(dialog.getByText(/不能重名/)).toBeVisible()
  await expect(rows).toHaveCount(2)
  let previousReport: string | undefined
  if (verifyWithJava) {
    const oldCases = await save('下载用例 JSON')
    const command =
      './cf test TBBPM ' +
      code +
      ' "$HOME/Downloads/' +
      file +
      '" --cases "$HOME/Downloads/' +
      oldCases +
      '"'
    await readBackCases(
      page,
      info,
      command,
      oldCases,
      'previous',
      info.outputPath(previous + '.xml')
    )
    previousReport = info.outputPath('reimport', oldCases + '.xml')
  }
  await rows
    .filter({ hasText: 'default' })
    .getByRole('button', { name: /编\s*辑/ })
    .click()
  await expect(button('导入并追加')).toHaveCount(0)
  const output = dialog.getByRole('textbox', { name: /完整预期输出/ })
  await expect(output).toHaveValue('{"message":"Welcome, World"}')
  await output.fill('{"message":"Welcome, CompileFlow"}')
  await button('确认预期并更新').click()
  const cases = await save('下载用例 JSON')
  expect(cases.startsWith(file + '.')).toBe(true)
  expect(JSON.parse(await readFile(info.outputPath('reimport', cases), 'utf8'))).toEqual([
    {
      name: 'custom',
      input: { name: "D'Arcy O'Connor" },
      expected: { message: "Welcome, D'Arcy O'Connor" },
    },
    { name: 'default', input: {}, expected: { message: 'Welcome, CompileFlow' } },
  ])
  const commands: string[] = []
  for (const [step, label] of [
    ['check', '复制预检命令'],
    ['run', '复制运行命令'],
    ['test', '复制测试命令'],
  ]) {
    await button(label).click()
    const args = ' TBBPM ' + code + ' "$HOME/Downloads/' + file + '"'
    const suffix = step === 'test' ? ' --cases "$HOME/Downloads/' + cases + '"' : ''
    await expect
      .poll(() => page.evaluate(() => navigator.clipboard.readText()))
      .toBe('./cf ' + step + args + suffix)
    commands.push(await page.evaluate(() => navigator.clipboard.readText()))
  }
  await writeFile(info.outputPath('reimport', 'tbbpm-commands.txt'), commands.join('\n') + '\n')
  await expect(page.locator('.ant-message-notice')).toHaveCount(0)
  await page.screenshot({ path: info.outputPath('reimport', 'tbbpm-guide.png') })
  if (verifyWithJava) {
    await readBackCases(page, info, commands[2], cases, 'updated', previousReport)
    if (previousReport)
      await reopenSavedReport(
        page,
        info,
        file,
        previousReport,
        info.outputPath('reimport', cases + '.xml')
      )
  }
}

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
