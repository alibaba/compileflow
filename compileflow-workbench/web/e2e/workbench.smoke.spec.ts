import { expect, test, type Page } from '@playwright/test'

import { exportDesignerXml } from './journey-helpers'

test('product home owns the root and showcases actual flow definitions', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/')
  await expect(page).toHaveURL(/\/$/)
  await expect(page.getByRole('heading', { level: 1 })).toContainText('流程随业务而变')
  await expect(page.getByRole('main')).not.toContainText(/QLExpress/i)
  const showcase = page.getByTestId('home-showcase')
  const preview = showcase.locator('[data-flow-preview="ready"]')
  await expect(preview.locator('[data-element-id]')).toHaveCount(6)
  await expect(preview.locator('svg > path[marker-end]')).toHaveCount(6)
  const inspection = showcase.getByTestId('home-node-inspection')
  const fork = preview.getByRole('button', { name: 'Fork', exact: true })
  await fork.click()
  await expect(fork).toHaveAttribute('aria-pressed', 'true')
  await expect(inspection).toContainText('Fork')
  await expect(inspection).toContainText(/入边\s*1/)
  await expect(inspection).toContainText(/出边\s*2/)
  await expect(showcase.getByRole('button', { name: 'TBBPM', exact: true })).toHaveAttribute(
    'aria-pressed',
    'true'
  )
  await showcase.getByRole('button', { name: 'BPMN', exact: true }).click()
  await expect(preview.locator('[data-element-id]')).toHaveCount(3)
  await expect(preview.locator('svg > path[marker-end]')).toHaveCount(3)
  await expect(inspection).not.toContainText('Fork')
  const decision = preview.getByRole('button', { name: 'Amount decision', exact: true })
  await decision.focus()
  await decision.press('Enter')
  await expect(inspection).toContainText('Amount decision')
  await expect(inspection).toContainText(/出边\s*2/)
  await showcase.getByRole('button', { name: 'XML 源码', exact: true }).click()
  await expect(showcase.locator('pre')).toContainText('learn.bpmn.branch-selection')
  await expect(showcase.locator('pre')).toContainText('exclusiveGateway')
  await showcase.getByRole('button', { name: 'TBBPM', exact: true }).click()
  await expect(showcase.locator('pre')).toContainText('learn.tbbpm.parallel')
  await expect(showcase.locator('pre')).toContainText('parallel')
  await showcase.getByRole('button', { name: '流程图', exact: true }).click()
  await expect(preview.locator('[data-element-id]')).toHaveCount(6)
  await showcase.getByRole('link', { name: /查看示例/ }).click()
  await expect(page).toHaveURL(/\/learn\/examples\/learn\.tbbpm\.parallel$/)
  await page.getByRole('banner').getByRole('link', { name: '返回首页' }).click()
  await expect(page).toHaveURL(/\/$/)
  await page.getByRole('link', { name: '开始设计' }).click()
  await expect(page).toHaveURL(/\/build$/)
})

test('product home stays readable in both themes across phone and desktop widths', async ({
  page,
}) => {
  await page.goto('/')
  for (const width of [320, 390, 576, 768, 1024, 1440]) {
    await page.setViewportSize({ width, height: 900 })
    await expect(page.getByTestId('home-showcase')).toBeVisible()
    await expect(page.getByRole('heading', { level: 1 })).toBeVisible()
    const mobileMenu = page.getByRole('button', { name: '打开导航菜单' })
    if (width < 768) await expect(mobileMenu).toBeVisible()
    else await expect(mobileMenu).toBeHidden()
    // matchMedia and the React navigation shell settle asynchronously after resize.
    await expect
      .poll(() => page.evaluate(() => document.documentElement.scrollWidth))
      .toBeLessThanOrEqual(width + 1)
  }
  await page.getByRole('button', { name: '切换到深色模式' }).click()
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
  await expect(
    page.getByTestId('home-showcase').locator('[data-flow-preview="ready"]')
  ).toBeVisible()
  await page.getByRole('button', { name: '切换到英文' }).click()
  await expect(page.getByRole('heading', { level: 1 })).toContainText(
    'Workflows that evolve with your business'
  )
  await expect(page.getByRole('link', { name: 'Start designing' })).toBeVisible()
  await expect(page.getByRole('main')).not.toContainText(/landing\./)
})

test('workspace prioritizes existing work and exposes all creation options', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/build')
  const myWork = page.getByRole('heading', { name: /流程库|Workflow library/ })
  await expect(myWork).toBeVisible()
  await expect(
    page.getByRole('heading', { name: /设计可编译的流程定义|Design workflows for execution/ })
  ).toBeVisible()
  await expect(page.getByRole('button', { name: /浏览示例|Browse examples/ })).toBeVisible()
  await expect(page.getByRole('button', { name: /新建 TBBPM|New TBBPM/ })).toBeVisible()
  await expect(page.getByRole('button', { name: /新建 BPMN|New BPMN/ })).toBeVisible()
})

for (const target of ['PROCESS', 'DURABLE'] as const) {
  test(`operate exposes only the ${target} execution target alongside deployment data`, async ({
    page,
  }) => {
    const durable = target === 'DURABLE'
    const path = durable ? '/operate/durable-runs' : '/operate/executions'
    const otherPath = durable ? '/operate/executions' : '/operate/durable-runs'
    await page.route('**/api/execution-capabilities', (route) =>
      route.fulfill({
        json: {
          target,
          environment: durable ? 'PRODUCTION' : 'PREVIEW',
          admissionEnabled: true,
          previewEnabled: !durable,
          resultsEnabled: durable,
          operatorEnabled: false,
          routeCompletion: durable ? 'AUTHORITY_VISIBLE' : 'LOCAL_EXECUTABLE',
        },
      })
    )
    if (durable) {
      await page.route(
        (url) => url.pathname === '/api/durable/runs',
        (route) => route.fulfill({ json: { items: [], nextCursor: null } })
      )
    }
    await page.setViewportSize({ width: 1440, height: 900 })
    await page.goto('/operate')
    await expect(page.getByRole('heading', { name: /最近部署|Recent deployments/ })).toBeVisible()
    const execution = page.getByRole('main').getByRole('button', {
      name: /执行与运行|Runs & execution/,
    })
    await expect(execution).toBeVisible()
    const sidebarLink = page.getByRole('link', { name: /执行与运行|Runs & execution/ })
    await expect(sidebarLink).toHaveAttribute('href', path)
    await expect(page.locator(`a[href="${otherPath}"]`)).toHaveCount(0)
    for (const observationPath of ['/operate/monitoring', '/operate/logs']) {
      await expect(page.locator(`a[href="${observationPath}"]`)).toHaveCount(durable ? 0 : 1)
    }
    await page.keyboard.press('Control+k')
    const search = page.getByRole('dialog', { name: /全局搜索|Global search/i })
    await expect(
      search.getByRole('button', {
        name: /查看或执行已发布流程|Inspect or execute published workflows/,
      })
    ).toBeVisible()
    await expect(
      search.getByRole('button', { name: /搜索执行日志|Search execution logs/ })
    ).toHaveCount(durable ? 0 : 1)
    await expect(
      search.getByRole('button', { name: /查看运行指标|View execution metrics/ })
    ).toHaveCount(durable ? 0 : 1)
    await page.keyboard.press('Escape')
    await expect(search).toHaveCount(0)

    await execution.click()
    await expect(page).toHaveURL(new RegExp(`${path}$`))
    if (durable) {
      for (const observationPath of ['/operate/monitoring', '/operate/logs']) {
        await page.goto(observationPath)
        const main = page.getByRole('main')
        await expect(
          main.getByText(/当前主机使用 Durable 执行|This host uses Durable/)
        ).toBeVisible()
        await expect(
          main.getByRole('link', { name: /执行与运行|Runs & execution/ })
        ).toHaveAttribute('href', path)
        await expect(main.getByRole('button', { name: /清理日志|Purge logs/ })).toHaveCount(0)
      }
    }
  })
}

test('empty designer offers a non-blocking guide and preserves usable canvas space', async ({
  page,
}) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/build/designer?modelType=tbbpm&source=new')
  const guide = page.getByText(/开始设计你的流程|Start building your flow/)
  await expect(guide).toBeVisible()
  const canvas = page.locator('.tbbpm-designer-content')
  expect((await canvas.boundingBox())!.width).toBeGreaterThanOrEqual(850)
  await page.locator('.drag-palette-item').first().click()
  await expect(page.locator('.x6-node')).toHaveCount(1)
  await expect(guide).toHaveCount(0)
})

test('document overview locates an entry point and transitions into the element inspector', async ({
  page,
}) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/build/designer?modelType=tbbpm&source=template&templateId=tpl-2')
  const overview = page.getByRole('region', { name: /流程概览|Flow overview/ })
  await expect(overview).toBeVisible()
  await expect(overview.locator('[data-document-metric="nodes"] dd')).toHaveText('3')
  await expect(overview.locator('[data-document-metric="connections"] dd')).toHaveText('2')
  await expect(page.locator('.x6-node')).toHaveCount(3)
  await overview
    .getByRole('button', { name: /定位 |Locate / })
    .first()
    .click()
  await expect(page.locator('.studio-node-summary')).toBeVisible()
  await expect(overview).toHaveCount(0)
  await expect(page.locator('.modified-indicator')).toHaveCount(0)
})

test('workspace and editor fit narrow viewports without horizontal page overflow', async ({
  page,
}) => {
  for (const width of [390, 576, 640, 768, 1024]) {
    await page.setViewportSize({ width, height: 844 })
    await page.goto('/build')
    await expect(page.getByRole('heading', { name: /流程库|Workflow library/ })).toBeVisible()
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(
      width + 1
    )
  }
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/build/designer?modelType=bpmn&source=new')
  await expect(page.getByText(/开始设计你的流程|Start building your flow/)).toBeVisible()
  await expect(
    page.getByText(/展开节点工具箱，添加第一个节点|Expand the node toolbox to add your first node/)
  ).toBeVisible()
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(391)
})

test('template gallery renders real flows and opens the selected document', async ({ page }) => {
  await page.goto('/build')
  await expect(page.locator('[data-flow-preview="ready"]')).toHaveCount(3)
  await expect(page.locator('[data-flow-preview="empty"]')).toHaveCount(1)
  await expect(page.locator('[data-flow-preview="unavailable"]')).toHaveCount(0)
  const template = page
    .getByRole('button', { name: /使用.*TBBPM.*TBBPM|Use TBBPM Greeting TBBPM/ })
    .first()
  await template.click()
  await expect(page.locator('.x6-node')).toHaveCount(3)
  await expect(page.locator('.x6-edge')).toHaveCount(2)
})

test('learn opens the exact runnable starter shown in the preview', async ({ page }) => {
  await page.goto('/learn')
  await expect(
    page.getByRole('heading', {
      name: /从一个流程开始|Start with a workflow/,
    })
  ).toBeVisible()
  await expect(page.getByRole('main')).not.toContainText(/QLExpress/i)
  await expect(page.getByText(/输入 \/ 输出映射|Input \/ output mapping/)).toBeVisible()
  await expect(page.locator('[data-flow-preview="ready"]')).toHaveCount(1)
  await page.getByRole('button', { name: /编辑问候流程|Edit greeting flow/ }).click()
  await expect(page.locator('.x6-node')).toHaveCount(3)
  await expect(page.locator('.x6-edge')).toHaveCount(2)
  await expect(page.locator('.tbbpm-node-scripttask .node-kind')).toBeVisible()
})

test('precision outline locates the real node and dock resizing preserves scale', async ({
  page,
}) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/build/designer?modelType=tbbpm&source=template&templateId=tpl-2')
  const task = page.locator('.tbbpm-node-scripttask')
  await expect(task).toBeVisible()
  const width = (await task.boundingBox())!.width
  await page
    .locator('.studio-explorer-tabs')
    .getByRole('button', { name: /^大纲$|^Outline$/ })
    .click()
  const outline = page.locator('.studio-outline')
  await outline.getByRole('textbox').fill('buildGreeting')
  await expect(outline.getByRole('button')).toHaveCount(1)
  await outline.getByRole('button').click()
  await expect(page.locator('.studio-node-summary')).toContainText('buildGreeting')
  const handle = page.getByRole('separator', { name: /调整属性面板宽度|Resize inspector/ })
  await handle.focus()
  const previousWidth = Number(await handle.getAttribute('aria-valuenow'))
  await handle.press('ArrowLeft')
  await expect(handle).toHaveAttribute('aria-valuenow', String(previousWidth + 16))
  await expect
    .poll(async () => Math.abs((await task.boundingBox())!.width - width))
    .toBeLessThan(0.5)
  await page.getByRole('button', { name: /^专注$|^Focus$/ }).click()
  await expect(page.getByRole('button', { name: /^专注$|^Focus$/ })).toHaveAttribute(
    'aria-pressed',
    'true'
  )
  await expect
    .poll(async () => (await page.locator('.tbbpm-designer-content').boundingBox())!.width)
    .toBeGreaterThan(1300)
  await expect
    .poll(async () => Math.abs((await task.boundingBox())!.width - width))
    .toBeLessThan(0.5)
})

test('build is a working document library and finds drafts in either view', async ({ page }) => {
  await page.goto('/build')
  await expect(page).toHaveURL(/\/build$/)
  await page.goto('/build/designer?modelType=tbbpm&source=template&templateId=tpl-2')
  await expect(page.locator('.tbbpm-node-scripttask')).toBeVisible()
  await page.goto('/build')
  const finder = page.getByRole('textbox', { name: /搜索流程|Find a flow/ })
  await expect(finder).toBeVisible()
  await finder.fill('no-matching-draft-12345')
  await expect(page.getByText(/没有匹配的流程|No matching flows/)).toBeVisible()
  await finder.clear()
  await expect(
    page.locator('button').filter({ has: page.locator('[class*="documentGlyph"]') })
  ).toHaveCount(1)
  await page.getByRole('button', { name: /^卡片$|^Grid$/ }).click()
  await expect(page.locator('[data-flow-preview="ready"]')).toHaveCount(4)
})

test('library search scope, count, and clear remain consistent for older drafts', async ({
  page,
}) => {
  const now = Date.now()
  const processes = Array.from({ length: 12 }, (_, i) => {
    const code = `library_flow_${i}`
    const name = i === 0 ? 'Archived greeting' : `Recent workflow ${i}`
    return {
      id: code,
      code,
      name,
      type: 'TBBPM',
      definition: `<bpm code="${code}" name="${name}"><start id="start" g="80,100,80,80"><transition to="end"/></start><end id="end" g="400,100,80,80"/></bpm>`,
      createdAt: now - 120_000 + i * 1000,
      updatedAt: now - 120_000 + i * 1000,
    }
  })
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/build')
  await page.locator('input[type="file"][accept=".json"]').setInputFiles({
    name: 'library.json',
    mimeType: 'application/json',
    buffer: Buffer.from(
      JSON.stringify({
        formatVersion: 1,
        workbenchVersion: '2.0.0',
        exportedAt: now,
        processes,
        snapshots: [],
        templates: [],
      })
    ),
  })
  const finder = page.getByRole('textbox', { name: /搜索流程|Find a flow/ })
  const filters = page.getByRole('group', { name: /流程筛选|Flow filter/ })
  const recent = filters.getByRole('button', { name: /最近编辑|Recently edited/ })
  const all = filters.getByRole('button', { name: /所有流程|All flows/ })
  const archived = page.getByRole('button', {
    name: /打开 Archived greeting|Open Archived greeting/,
  })
  await expect(recent).toHaveAttribute('aria-pressed', 'true')
  await expect(page.getByText(/显示 10 \/ 10 个流程|Showing 10 \/ 10 flows/)).toBeVisible()
  await expect(archived).toHaveCount(0)
  await finder.fill('Archived greeting')
  await expect(all).toHaveAttribute('aria-pressed', 'true')
  await expect(archived).toBeVisible()
  await expect(page.getByText(/显示 1 \/ 1 个流程|Showing 1 \/ 1 flows/)).toBeVisible()
  await recent.click()
  await expect(recent).toHaveAttribute('aria-pressed', 'true')
  await expect(archived).toHaveCount(0)
  await expect(page.getByText(/没有匹配的流程|No matching flows/)).toBeVisible()
  await all.click()
  await expect(archived).toBeVisible()
  await page.getByRole('button', { name: /^卡片$|^Grid$/ }).click()
  await expect(archived.locator('[data-flow-preview="ready"]')).toBeVisible()
  await page.getByRole('button', { name: /^清除$|^Clear$/ }).click()
  await expect(finder).toBeFocused()
  await expect(finder).toHaveValue('')
  await expect(all).toHaveAttribute('aria-pressed', 'true')
  await expect(page.getByText(/显示 12 \/ 12 个流程|Showing 12 \/ 12 flows/)).toBeVisible()
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(391)
})

test('switches saved documents through the session bar and preserves independent undo history', async ({
  page,
}) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/build/designer?modelType=tbbpm&source=template&templateId=tpl-2')
  await expect(page).toHaveURL(/processId=/)
  const firstId = new URL(page.url()).searchParams.get('processId')!
  const title = page.getByRole('button', { name: '重命名流程' })
  const name = page.getByRole('searchbox', { name: '重命名流程' })
  const activeSession = page.locator('.document-session.current')
  const original = await activeSession.locator('.document-session-name').textContent()
  await title.click()
  await name.fill('Session Alpha')
  await name.press('Enter')
  await expect(title).toContainText('Session Alpha')
  await page.locator('.document-library-link').click()
  await page.getByRole('dialog').getByRole('button', { name: '保存并离开' }).click()
  await expect(page).toHaveURL(/\/build$/)
  await page.getByRole('button', { name: /新建 BPMN|New BPMN/ }).click()
  await expect(page).toHaveURL(/processId=/)
  await expect(page.locator('.bpmn-designer')).toBeVisible()
  await expect(page.locator('.document-session-bar')).toContainText('Session Alpha')
  const tab = page.locator('.document-session-open').filter({ hasText: 'Session Alpha' })
  await tab.click()
  await expect(page).toHaveURL(new RegExp('processId=' + firstId))
  await expect(title).toContainText('Session Alpha')
  await page.keyboard.press('Control+z')
  await expect(title).not.toContainText('Session Alpha')
  await expect(activeSession.locator('.document-session-name')).toHaveText(original!.trim())
  await expect(activeSession.locator('.document-session-dirty')).toHaveCount(1)
  await page.keyboard.press('Control+Shift+z')
  await expect(title).toContainText('Session Alpha')
  await expect(activeSession.locator('.document-session-dirty')).toHaveCount(0)
})

test('the active document stays visible when new documents overflow the session strip', async ({
  page,
}) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/build/designer?modelType=tbbpm&source=template&templateId=tpl-2')
  await expect(page).toHaveURL(/processId=/)
  const strip = page.locator('.document-session-strip')
  const current = strip.locator('.document-session.current')
  await expect(current).toBeVisible()
  const firstId = new URL(page.url()).searchParams.get('processId')!
  for (let i = 0; i < 3; i++) {
    await page.locator('.document-library-link').click()
    await expect(page).toHaveURL(/\/build$/)
    await page.getByRole('button', { name: /新建 BPMN|New BPMN/ }).click()
    await expect(page).toHaveURL(/processId=/)
    await expect(strip.locator('.document-session')).toHaveCount(i + 2)
  }
  const activeIsWithinStrip = () =>
    strip.evaluate((element) => {
      const active = element.querySelector('.document-session.current')!
      const viewport = element.getBoundingClientRect()
      const tab = active.getBoundingClientRect()
      return tab.left >= viewport.left - 1 && tab.right <= viewport.right + 1
    })
  expect(await strip.evaluate((element) => element.scrollWidth > element.clientWidth)).toBe(true)
  await expect.poll(activeIsWithinStrip).toBe(true)

  // Returning to the first document must not leave the current tab hidden to the left.
  await strip.locator('.document-session-open').first().click()
  await expect(page).toHaveURL(new RegExp('processId=' + firstId))
  await expect.poll(activeIsWithinStrip).toBe(true)

  await page.setViewportSize({ width: 1440, height: 900 })
  await strip.locator('.document-session-open').last().click()
  await expect.poll(activeIsWithinStrip).toBe(true)
  await page.setViewportSize({ width: 390, height: 844 })
  await expect.poll(activeIsWithinStrip).toBe(true)
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(391)
})

test('business inspector opens the node configuration first and keeps its name editable', async ({
  page,
}) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/build/designer?modelType=tbbpm&source=template&templateId=tpl-2')
  const task = page.locator('.tbbpm-node-scripttask')
  await expect(task).toBeVisible()
  await task.click()
  const inspector = page.locator('.tbbpm-designer-right-sider')
  await expect(inspector.getByRole('tab', { name: /脚本/ })).toHaveAttribute(
    'aria-selected',
    'true'
  )
  const name = inspector.getByRole('textbox', { name: '节点名称', exact: true })
  await expect(name).toBeVisible()
  await expect(name).toHaveCount(1)
  await name.fill('Build greeting updated')
  await expect(task).toContainText('Build greeting updated')
  await inspector.getByRole('tab', { name: '通用', exact: true }).click()
  await expect(name).toHaveValue('Build greeting updated')
  await expect(inspector.getByRole('textbox', { name: '节点 ID', exact: true })).toBeDisabled()
  await expect(inspector.getByRole('textbox', { name: '节点类型', exact: true })).toBeDisabled()
  await expect(inspector.getByRole('textbox', { name: '节点说明', exact: true })).toBeVisible()
  await inspector.getByRole('tab', { name: /脚本/ }).click()
  await expect(name).toHaveValue('Build greeting updated')
})

async function cameraMarker(page: Page) {
  const node = await page.locator('.tbbpm-node-scripttask').first().boundingBox()
  const viewport = await page.locator('.x6-graph-scroller').boundingBox()
  if (!node || !viewport) throw new Error('Canvas camera unavailable')
  return {
    width: node.width,
    x: node.x + node.width / 2 - viewport.x - viewport.width / 2,
    y: node.y + node.height / 2 - viewport.y - viewport.height / 2,
  }
}

test('saved documents restore their world camera, selection and explorer context', async ({
  page,
}) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/build/designer?modelType=tbbpm&source=template&templateId=tpl-2')
  await expect(page).toHaveURL(/processId=/)
  const a = new URL(page.url()).searchParams.get('processId')!
  const task = page.locator('.tbbpm-node-scripttask').first()
  await expect(task).toBeVisible()
  await task.click()
  await expect(page.locator('.studio-node-summary')).toContainText('buildGreeting')
  await page
    .locator('.studio-explorer-tabs')
    .getByRole('button', { name: '大纲', exact: true })
    .click()
  const viewport = page.locator('.x6-graph-scroller')
  const initial = await cameraMarker(page)
  await page.getByRole('button', { name: '放大', exact: true }).click()
  await page.getByRole('button', { name: '放大', exact: true }).click()
  await expect
    .poll(async () => (await cameraMarker(page)).width)
    .toBeGreaterThan(initial.width + 10)
  await viewport.evaluate((element) => {
    element.scrollLeft += 60
    element.scrollTop += 40
  })
  await expect
    .poll(async () => Math.abs((await cameraMarker(page)).x - initial.x))
    .toBeGreaterThan(20)
  const saved = await cameraMarker(page)
  await page.locator('.document-library-link').click()
  await expect(page).toHaveURL(/\/build$/)
  await page.getByRole('button', { name: /新建 BPMN|New BPMN/ }).click()
  await expect(page.locator('.bpmn-designer')).toBeVisible()
  await expect(
    page.locator('.studio-explorer-tabs').getByRole('button', { name: '节点', exact: true })
  ).toHaveAttribute('aria-pressed', 'true')
  await page.locator('.document-session-open').first().click()
  await expect(page).toHaveURL(new RegExp('processId=' + a))
  await expect(task).toBeVisible()
  await expect(page.locator('.studio-node-summary')).toContainText('buildGreeting')
  await expect(
    page.locator('.studio-explorer-tabs').getByRole('button', { name: '大纲', exact: true })
  ).toHaveAttribute('aria-pressed', 'true')
  await expect
    .poll(async () => Math.abs((await cameraMarker(page)).width - saved.width))
    .toBeLessThan(0.5)
  await expect.poll(async () => Math.abs((await cameraMarker(page)).x - saved.x)).toBeLessThan(4)
  await expect.poll(async () => Math.abs((await cameraMarker(page)).y - saved.y)).toBeLessThan(4)
})

test('a saved code view restores its own camera after switching to another TBBPM document', async ({
  page,
}) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/build/designer?modelType=tbbpm&source=template&templateId=tpl-2')
  await expect(page).toHaveURL(/processId=/)
  const a = new URL(page.url()).searchParams.get('processId')!
  await expect(page.locator('.tbbpm-node-scripttask')).toBeVisible()
  await page.getByRole('button', { name: '放大', exact: true }).click()
  await page.getByRole('button', { name: '放大', exact: true }).click()
  await expect.poll(async () => (await cameraMarker(page)).width).toBeGreaterThan(150)
  const saved = await cameraMarker(page)
  await page.getByTestId('designer-tab-xml').click()
  await expect(
    page.getByRole('tab').filter({ has: page.getByTestId('designer-tab-xml') })
  ).toHaveAttribute('aria-selected', 'true')
  await page.locator('.document-library-link').click()
  await expect(page).toHaveURL(/\/build$/)
  await page.getByRole('button', { name: /新建 TBBPM|New TBBPM/ }).click()
  await expect(page.locator('.tbbpm-designer')).toBeVisible()
  await expect(
    page.getByRole('tab').filter({ has: page.getByTestId('designer-tab-visual') })
  ).toHaveAttribute('aria-selected', 'true')
  await page.locator('.document-session-open').first().click()
  await expect(page).toHaveURL(new RegExp('processId=' + a))
  await expect(
    page.getByRole('tab').filter({ has: page.getByTestId('designer-tab-xml') })
  ).toHaveAttribute('aria-selected', 'true')
  await page.getByTestId('designer-tab-visual').click()
  await expect(page.locator('.tbbpm-node-scripttask')).toBeVisible()
  await expect
    .poll(async () => Math.abs((await cameraMarker(page)).width - saved.width))
    .toBeLessThan(0.5)
  await expect.poll(async () => Math.abs((await cameraMarker(page)).x - saved.x)).toBeLessThan(4)
  await expect.poll(async () => Math.abs((await cameraMarker(page)).y - saved.y)).toBeLessThan(4)
})

async function edgeMidpoint(page: Page, index: number) {
  return page
    .locator('.x6-edge')
    .nth(index)
    .locator('path')
    .first()
    .evaluate((path: SVGPathElement) => {
      const point = path.getPointAtLength(path.getTotalLength() / 2)
      const screen = point.matrixTransform(path.getScreenCTM()!)
      return { x: screen.x, y: screen.y }
    })
}

test('inserts on a TBBPM edge through the context menu as one undoable edit', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/build/designer?modelType=tbbpm&source=template&templateId=tpl-2')
  await expect(page.locator('.x6-node')).toHaveCount(3)
  await expect(page.locator('.x6-edge')).toHaveCount(2)
  const point = await edgeMidpoint(page, 0)
  await page.mouse.click(point.x, point.y, { button: 'right' })
  const action = page.getByText('在连线上插入节点', { exact: true })
  await expect(action).toBeVisible()
  await action.click()
  await page.getByRole('menuitem', { name: '脚本任务', exact: true }).click()
  await expect(page.locator('.x6-node')).toHaveCount(4)
  await expect(page.locator('.x6-edge')).toHaveCount(3)
  await expect(
    page.locator('.studio-node-summary').getByRole('textbox', { name: '节点名称' })
  ).toHaveValue('脚本任务')
  await page.keyboard.press('Control+z')
  await expect(page.locator('.x6-node')).toHaveCount(3)
  await expect(page.locator('.x6-edge')).toHaveCount(2)
  await page.keyboard.press('Control+Shift+z')
  await expect(page.locator('.x6-node')).toHaveCount(4)
  await expect(page.locator('.x6-edge')).toHaveCount(3)
})

test('inserts from a BPMN edge inspector and supports atomic undo', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/build/designer?modelType=bpmn&source=example&exampleId=learn.bpmn.routing')
  await expect(page.locator('.x6-node')).toHaveCount(5)
  const edge = page.locator('.x6-edge[data-cell-id="highValue"] path').first()
  // Several orthogonal routes share a segment. Click a point actually hit-tested
  // to the chosen connection rather than assuming its geometric midpoint is visible.
  const point = await edge.evaluate((path: SVGPathElement) => {
    const matrix = path.getScreenCTM()!
    for (let i = 1; i < 20; i++) {
      const p = path.getPointAtLength((path.getTotalLength() * i) / 20).matrixTransform(matrix)
      if (
        document.elementFromPoint(p.x, p.y)?.closest('.x6-edge')?.getAttribute('data-cell-id') ===
        'highValue'
      )
        return { x: p.x, y: p.y }
    }
    return null
  })
  expect(point).not.toBeNull()
  await page.mouse.dblclick(point!.x, point!.y)
  const button = page.getByRole('button', { name: '在连线上插入节点', exact: true })
  await expect(button).toBeVisible()
  await button.click()
  await page.getByRole('menuitem', { name: '脚本任务', exact: true }).click()
  await expect(page.locator('.x6-node')).toHaveCount(6)
  await expect(page.locator('.x6-edge')).toHaveCount(6)
  await page.keyboard.press('Control+z')
  await expect(page.locator('.x6-node')).toHaveCount(5)
  await expect(page.locator('.x6-edge')).toHaveCount(5)
})

const nestedTbbpm = `<bpm code="scope.navigation" name="Nested navigation">
  <start id="start" name="Root start" g="20,30,32,32"><transition to="outer"/></start>
  <while id="outer" name="Outer loop" condition="false" g="180,20,220,120">
    <start id="s1" name="Inner start" g="40,250,32,32"><transition to="inner"/></start>
    <subBpm id="inner" name="Review scope" g="210,240,220,120">
      <start id="s2" name="Review start" g="40,530,32,32"><transition to="task"/></start>
      <scriptTask id="task" name="Review task" g="220,520,200,100"><action type="script" language="qlexpress"><code>1</code></action><transition to="e2"/></scriptTask>
      <end id="e2" name="Review end" g="550,540,32,32"/>
      <transition to="e1"/>
    </subBpm>
    <end id="e1" name="Inner end" g="580,270,32,32"/>
    <transition to="end"/>
  </while>
  <end id="end" name="Root end" g="600,40,32,32"/>
</bpm>`
const nestedBpmn = `<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" targetNamespace="urn:scope-navigation">
 <process id="scope.navigation" name="Nested navigation" isExecutable="true">
  <startEvent id="start" name="Root start"/>
  <subProcess id="outer" name="Outer loop">
    <startEvent id="s1" name="Inner start"/>
    <subProcess id="inner" name="Review scope">
      <startEvent id="s2" name="Review start"/>
      <scriptTask id="task" name="Review task" scriptFormat="qlexpress"><script>1</script></scriptTask>
      <endEvent id="e2" name="Review end"/>
      <sequenceFlow id="f3" sourceRef="s2" targetRef="task"/>
      <sequenceFlow id="f4" sourceRef="task" targetRef="e2"/>
    </subProcess>
    <endEvent id="e1" name="Inner end"/>
    <sequenceFlow id="f1" sourceRef="s1" targetRef="inner"/>
    <sequenceFlow id="f2" sourceRef="inner" targetRef="e1"/>
  </subProcess>
  <endEvent id="end" name="Root end"/>
  <sequenceFlow id="f0" sourceRef="start" targetRef="outer"/>
  <sequenceFlow id="f5" sourceRef="outer" targetRef="end"/>
 </process>
</definitions>`

for (const [model, xml] of [
  ['tbbpm', nestedTbbpm],
  ['bpmn', nestedBpmn],
] as const) {
  test(`${model} nested scope navigation preserves the complete editable graph`, async ({
    page,
  }) => {
    await page.setViewportSize({ width: 1440, height: 900 })
    await page.goto('/build/designer?modelType=' + model + '&source=new')
    await expect(page).toHaveURL(/processId=/)
    await expect(page.locator('.x6-graph')).toBeVisible()
    const [chooser] = await Promise.all([
      page.waitForEvent('filechooser'),
      (async () => {
        await page.locator('.header-more-btn').click()
        await page.getByText('导入 XML', { exact: true }).click()
      })(),
    ])
    await chooser.setFiles({
      name: model === 'bpmn' ? 'nested.bpmn' : 'nested.bpm',
      mimeType: 'application/xml',
      buffer: Buffer.from(xml),
    })
    await expect(page.locator('.x6-node')).toHaveCount(9)
    await expect(page.locator('.x6-edge')).toHaveCount(6)
    await expect(page.locator('.status-bar-stat').nth(0)).toHaveText('9 个节点')
    await expect(page.locator('.status-bar-stat').nth(1)).toHaveText('6 条连线')
    const before = await exportDesignerXml(page)
    const nav = page.getByRole('navigation', { name: '流程作用域导航' })
    const browse = nav.getByRole('button', { name: '查看当前作用域' })
    await expect(nav.getByRole('button', { name: '根流程', exact: true })).toHaveAttribute(
      'aria-current',
      'location'
    )
    await browse.click()
    await page.getByRole('menuitem', { name: /Outer loop/ }).click()
    await expect(nav.getByRole('button', { name: 'Outer loop', exact: true })).toHaveAttribute(
      'aria-current',
      'location'
    )
    await browse.click()
    await page.getByRole('menuitem', { name: /Review scope/ }).click()
    await expect(nav.getByRole('button', { name: 'Review scope', exact: true })).toHaveAttribute(
      'aria-current',
      'location'
    )
    await browse.click()
    await page.getByRole('menuitem', { name: /Review task/ }).click()
    await expect(page.locator('.studio-node-summary')).toContainText('task')
    await expect(nav.getByRole('button', { name: 'Review scope', exact: true })).toHaveAttribute(
      'aria-current',
      'location'
    )
    const fitButton = nav.getByRole('button', { name: '定位作用域', exact: true })
    // The breadcrumb bar and the floating Focus action must not overlap.
    await expect
      .poll(() =>
        fitButton.evaluate((el) => {
          const rect = el.getBoundingClientRect()
          return el.contains(
            document.elementFromPoint(rect.x + rect.width / 2, rect.y + rect.height / 2)
          )
        })
      )
      .toBe(true)
    await fitButton.click()
    await page.screenshot({ path: test.info().outputPath('nested-desktop.png') })
    await page.setViewportSize({ width: 390, height: 844 })
    await expect(nav).toBeVisible()
    await expect(fitButton).toBeVisible()
    await expect
      .poll(() => page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1))
      .toBe(true)
    await page.screenshot({ path: test.info().outputPath('nested-mobile.png') })
    await page.setViewportSize({ width: 1440, height: 900 })
    await nav.getByRole('button', { name: '根流程', exact: true }).click()
    await expect(nav.getByRole('button', { name: '根流程', exact: true })).toHaveAttribute(
      'aria-current',
      'location'
    )
    await expect(page.locator('.x6-node')).toHaveCount(9)
    await expect(page.locator('.x6-edge')).toHaveCount(6)
    expect(await exportDesignerXml(page)).toBe(before)
  })
}

test('large flow navigation keeps every result reachable through bounded pages', async ({
  page,
}) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/build/designer?modelType=tbbpm&source=new')
  await expect(page.locator('.x6-graph')).toBeVisible()
  // A real imported nested definition: 123 immediate children plus a root container.
  const children = Array.from({ length: 123 }, (_, i) => {
    const tag = i === 0 ? 'start' : i === 122 ? 'end' : 'scriptTask'
    const action =
      tag === 'scriptTask'
        ? '<action type="script" language="qlexpress"><code>1</code></action>'
        : ''
    const transition = i === 122 ? '' : `<transition to="task${i + 1}"/>`
    return `<${tag} id="task${i}" name="Task ${i}" g="${60 + (i % 10) * 180},${220 + Math.floor(i / 10) * 90},140,48">${action}${transition}</${tag}>`
  }).join('')
  const xml = `<bpm code="large.navigation" name="Large navigation"><start id="start" g="20,30,32,32"><transition to="outer"/></start><subBpm id="outer" name="Review scope" g="180,20,220,120">${children}<transition to="end"/></subBpm><end id="end" g="600,40,32,32"/></bpm>`
  const chooser = page.waitForEvent('filechooser')
  await page.locator('.header-more-btn').click()
  await page.getByText('导入 XML', { exact: true }).click()
  await (
    await chooser
  ).setFiles({ name: 'large.bpm', mimeType: 'application/xml', buffer: Buffer.from(xml) })
  await expect(page.locator('.x6-node')).toHaveCount(126)
  await expect(page.locator('.status-bar-stat').nth(0)).toHaveText('126 个节点')
  await expect(page.locator('.status-bar-stat').nth(1)).toHaveText('124 条连线')
  const before = await exportDesignerXml(page)
  await page
    .locator('.studio-explorer-tabs')
    .getByRole('button', { name: '大纲', exact: true })
    .click()
  const outline = page.locator('.studio-outline')
  await expect(outline.locator('li')).toHaveCount(100)
  await outline.getByRole('button', { name: '下一页', exact: true }).click()
  await expect(outline.locator('li')).toHaveCount(26)
  await outline.getByRole('textbox').fill('Review scope')
  await expect(outline.locator('li')).toHaveCount(100)
  await page.getByRole('button', { name: '搜索节点（Ctrl+F）' }).click()
  const dialog = page.getByRole('dialog').filter({ hasText: '搜索节点' })
  const search = dialog.getByRole('searchbox', { name: '搜索节点' })
  await search.fill('Task')
  await expect(dialog.locator('.node-search-result-item')).toHaveCount(60)
  await dialog.getByRole('button', { name: '下一页', exact: true }).click()
  await expect(dialog.locator('.node-search-result-item')).toHaveCount(60)
  await dialog.getByRole('button', { name: '下一页', exact: true }).click()
  await expect(dialog.locator('.node-search-result-item')).toHaveCount(3)
  await search.fill('task122')
  await expect(dialog.locator('.node-search-result-item')).toHaveCount(1)
  await dialog.locator('.node-search-result-item').click()
  await expect(dialog).not.toBeVisible()
  const nav = page.getByRole('navigation', { name: '流程作用域导航' })
  await expect(nav.getByRole('button', { name: 'Review scope', exact: true })).toHaveAttribute(
    'aria-current',
    'location'
  )
  await nav.getByRole('button', { name: '查看当前作用域' }).click()
  const popup = page.locator('.studio-scope-popup:visible')
  await expect(popup.getByRole('menuitem')).toHaveCount(60)
  await popup.getByRole('button', { name: '下一页', exact: true }).click()
  await expect(popup.getByRole('menuitem')).toHaveCount(60)
  await popup.getByRole('textbox', { name: '搜索当前作用域' }).fill('task121')
  await expect(popup.getByRole('menuitem')).toHaveCount(1)
  await popup.getByRole('menuitem').click()
  await expect(popup).not.toBeVisible()
  await expect(page.locator('.x6-node')).toHaveCount(126)
  expect(await exportDesignerXml(page)).toBe(before)
})

test('canvas commands keep a single zoom surface and protect the hidden canvas', async ({
  page,
}) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/build/designer?modelType=tbbpm&source=template&templateId=tpl-2')
  await expect(page.locator('.x6-node')).toHaveCount(3)
  const toolbar = page.getByRole('toolbar', { name: '画布工具栏' })
  const zoomIn = page.getByRole('button', { name: '放大', exact: true })
  const zoomOut = page.getByRole('button', { name: '缩小', exact: true })
  const reset = page.getByRole('button', { name: '重置缩放', exact: true })
  await expect(toolbar.getByRole('button')).toHaveCount(6)
  await expect(zoomIn).toHaveCount(1)
  await expect(zoomOut).toHaveCount(1)
  await reset.click()
  await expect(reset).toContainText('100%')
  await zoomIn.click()
  await expect(reset).toContainText('110%')
  await toolbar.getByRole('button', { name: '适应画布', exact: true }).focus()
  await page.keyboard.press('Control+-')
  await expect(reset).toContainText('100%')
  await toolbar.getByRole('button', { name: '更多画布操作', exact: true }).click()
  await expect(page.getByRole('menuitem', { name: /左对齐/ })).toBeDisabled()
  await expect(page.getByRole('menuitem', { name: /重置视图/ })).toBeEnabled()
  await page.keyboard.press('Escape')
  await page.locator('.x6-node').first().click()
  await page.getByTestId('designer-tab-xml').click()
  await expect(zoomIn).toBeDisabled()
  await expect(zoomOut).toBeDisabled()
  await expect(reset).toBeDisabled()
  await page.keyboard.press('Delete')
  await page.keyboard.press('Control+d')
  await page.getByTestId('designer-tab-visual').click()
  await expect(page.locator('.x6-node')).toHaveCount(3)
  await expect(page.locator('.x6-edge')).toHaveCount(2)
  await expect(reset).toContainText('100%')
  await expect(zoomIn).toBeEnabled()
  await page.setViewportSize({ width: 390, height: 844 })
  await expect(toolbar.getByRole('button', { name: '节点导航' })).toBeVisible()
  await expect(toolbar.getByRole('button')).toHaveCount(7)
  for (const button of [zoomIn, zoomOut, reset]) {
    await expect
      .poll(async () => {
        const box = await button.boundingBox()
        return Boolean(box && box.width >= 44 && box.height >= 44)
      })
      .toBe(true)
  }
  await expect
    .poll(() => page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1))
    .toBe(true)
  await zoomOut.click()
  await expect(reset).toContainText('90%')
})

test('workspaces use theme-native task surfaces and keep the branded homepage', async ({
  page,
}) => {
  for (const [path, variant] of [
    ['/', 'hero'],
    ['/learn', 'workspace'],
    ['/build', 'workspace'],
    ['/operate', 'workspace'],
  ]) {
    await page.goto(path)
    const stage = page.locator('section[data-stage-variant]').first()
    await expect(stage).toHaveAttribute('data-stage-variant', variant)
    const image = await stage.evaluate((element) => getComputedStyle(element).backgroundImage)
    expect(image === 'none').toBe(variant === 'workspace')
  }
})

test('deployment details stay readable on mobile and the demo setup is optional', async ({
  page,
}) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/operate/deployments/deploy-001')
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('order-approval-bpmn')
  const notice = page.locator('details').filter({ hasText: '连接说明' })
  const instruction = notice.locator('code')
  await expect(instruction).toBeHidden()
  await notice.locator('summary').click()
  await expect(instruction).toBeVisible()
  await expect(page.getByText(/不代表引擎实际输出/)).toBeVisible()
  await notice.locator('summary').click()
  await expect(instruction).toBeHidden()
  const details = page.locator('.ant-descriptions').first()
  await expect(details.locator('.ant-descriptions-item-label').first()).toBeVisible()
  const fieldsPerRow = () =>
    details
      .locator('tr')
      .evaluateAll((rows) =>
        Math.max(
          0,
          ...rows.map((row) => row.querySelectorAll('.ant-descriptions-item-label').length)
        )
      )
  await expect.poll(fieldsPerRow).toBe(1)
  await page.setViewportSize({ width: 1440, height: 900 })
  await expect.poll(fieldsPerRow).toBe(2)
})

test('monitoring section navigation reaches the selected panel and preserves the time range', async ({
  page,
}) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/operate/monitoring?timeRange=6h')
  const navigation = page.getByRole('navigation', { name: '监控页内导航' })
  await navigation.getByRole('link', { name: '异步调用记录', exact: true }).click()
  await expect(page).toHaveURL(/timeRange=6h#monitoring-invocations$/)
  await expect
    .poll(() =>
      page.locator('#monitoring-invocations').evaluate((element) => {
        const { top } = element.getBoundingClientRect()
        return top >= 0 && top < innerHeight / 2
      })
    )
    .toBe(true)
})

test('the invocation ledger link opens the exact monitoring section', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/operate/executions')
  await page.getByRole('link', { name: '查看调用记录', exact: true }).click()
  await expect(page).toHaveURL(/\/operate\/monitoring#monitoring-invocations$/)
  const panel = page.locator('#monitoring-invocations')
  await expect(panel).toBeFocused()
  await expect
    .poll(() =>
      panel.evaluate((element) => {
        const { top } = element.getBoundingClientRect()
        return top >= 0 && top < innerHeight / 2
      })
    )
    .toBe(true)
  await page.goBack()
  await expect(page.getByRole('heading', { level: 1, name: '流程执行' })).toBeVisible()
})

test('the example editor action precedes the reading content on a narrow screen', async ({
  page,
}) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/learn/examples/learn.bpmn.branch-selection')
  const open = page.getByRole('button', { name: /在设计器中打开|打开设计器/ })
  await expect(open).toHaveCount(1)
  await expect(open).toBeInViewport()
  const action = await open.boundingBox()
  const tabs = await page.getByRole('tablist').first().boundingBox()
  expect(action).not.toBeNull()
  expect(tabs).not.toBeNull()
  expect(action!.y + action!.height).toBeLessThan(tabs!.y)
  await open.click()
  await expect(page).toHaveURL(/\/build\/designer/)
  await expect(page.locator('.x6-node')).not.toHaveCount(0)
})

test('Process and Durable execution inputs use the same responsive route and JSON layout', async ({
  page,
}) => {
  for (const target of ['PROCESS', 'DURABLE'] as const) {
    await page.route('**/api/execution-capabilities', (route) =>
      route.fulfill({
        json: {
          target,
          environment: 'PRODUCTION',
          admissionEnabled: true,
          previewEnabled: false,
          resultsEnabled: false,
          operatorEnabled: false,
          routeCompletion: target === 'PROCESS' ? 'LOCAL_EXECUTABLE' : 'AUTHORITY_VISIBLE',
        },
      })
    )
    if (target === 'DURABLE') {
      await page.route('**/api/durable/runs**', (route) =>
        route.fulfill({ json: { items: [], nextCursor: null } })
      )
    }
    await page.setViewportSize({ width: 1440, height: 900 })
    await page.goto(target === 'PROCESS' ? '/operate/executions' : '/operate/durable-runs')
    const params = page.getByLabel('输入参数（JSON）', { exact: true })
    const form = page.locator('form').filter({ has: params })
    const code = form.getByLabel('流程编码', { exact: true })
    await expect(params).toBeVisible()
    await expect(code).toBeVisible()
    const inputs = form.locator('[class*="executionInputs"]')
    const routeFields = inputs.locator('[class*="routeInputs"]')
    const parameterFields = inputs.locator('[class*="parameters"]')
    await expect
      .poll(async () => {
        const p = await parameterFields.boundingBox(),
          c = await routeFields.boundingBox()
        return !!p && !!c && p.x > c.x + c.width && Math.abs(p.y - c.y) < 2
      })
      .toBe(true)
    await params.fill('{"amount":1.00,"large":9007199254740993}')
    await page.setViewportSize({ width: 390, height: 844 })
    await expect
      .poll(async () => {
        const p = await parameterFields.boundingBox(),
          c = await routeFields.boundingBox()
        return (
          !!p &&
          !!c &&
          p.y >= c.y + c.height - 1 &&
          Math.abs(p.x - c.x) < 2 &&
          Math.abs(p.width - c.width) < 2
        )
      })
      .toBe(true)
    await expect(params).toHaveValue('{"amount":1.00,"large":9007199254740993}')
    await expect
      .poll(() => page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1))
      .toBe(true)
    await page.unroute('**/api/execution-capabilities')
  }
})

test('home diagram tracks selection into XML and opens that definition in the editor', async ({
  page,
}) => {
  await page.goto('/')
  const showcase = page.getByTestId('home-showcase')
  const diagram = showcase.getByRole('group', { name: '流程图', exact: true })
  await showcase.getByRole('button', { name: '暂停流向演示' }).click()
  await expect(diagram).toHaveAttribute('data-playing', 'false')
  await showcase.getByRole('button', { name: '播放流向演示' }).click()
  await expect(diagram).toHaveAttribute('data-playing', 'true')
  const join = diagram.getByRole('button', { name: 'Join', exact: true })
  await join.press('Space')
  await expect(diagram).toHaveAttribute('data-playing', 'false')
  await showcase.getByRole('button', { name: 'XML 源码' }).click()
  const selection = showcase.locator('pre code mark')
  await expect(selection).toContainText('id="join"')
  await expect(selection).toBeInViewport()
  await showcase.getByRole('button', { name: '流程图', exact: true }).click()
  await expect(join).toHaveAttribute('aria-pressed', 'true')
  await showcase.getByRole('button', { name: 'BPMN', exact: true }).click()
  await expect(showcase.getByTestId('home-node-inspection')).not.toContainText('Join')
  await expect(diagram.locator('text').filter({ hasText: 'amount >= 100' })).toBeVisible()
  const edit = showcase.getByRole('link', { name: '编辑示例' })
  const target = new URL((await edit.getAttribute('href'))!, page.url())
  expect(target.searchParams.get('source')).toBe('example')
  expect(target.searchParams.get('exampleId')).toBe('learn.bpmn.branch-selection')
  await edit.click()
  await expect(page.getByRole('heading', { name: 'BPMN Branch Selection' })).toBeVisible()
  await expect(page.locator('.x6-node').filter({ hasText: 'Amount decision' })).toBeVisible()
  await expect(page.locator('.x6-node')).toHaveCount(3)
  await expect(page.locator('.x6-edge')).toHaveCount(3)
})

test('parallel example keeps compact gateway names readable in the designer', async ({ page }) => {
  await page.goto('/')
  await page.getByTestId('home-showcase').getByRole('link', { name: '编辑示例' }).click()
  const gateways = page.locator('.x6-node .tbbpm-node-parallel .node-label')
  await expect(gateways).toHaveText(['Fork', 'Join'])
  for (const label of ['Fork', 'Join']) {
    const gateway = gateways.filter({ hasText: label })
    await expect(gateway).toBeVisible()
    expect(await gateway.evaluate((el) => el.scrollWidth <= el.clientWidth)).toBe(true)
    await gateway.click()
    await expect(page.locator('.x6-node-selected')).toContainText(label)
    await page.getByRole('button', { name: '放大', exact: true }).click()
  }
  await expect(page.locator('.x6-edge')).toHaveCount(6)
})

test('reduced motion and keyboard inspection work across home and Learn', async ({ page }) => {
  await page.emulateMedia({ reducedMotion: 'reduce' })
  await page.goto('/')
  const showcase = page.getByTestId('home-showcase')
  await expect(showcase.getByRole('group', { name: '流程图', exact: true })).toHaveAttribute(
    'data-playing',
    'false'
  )
  await expect(showcase.getByRole('button', { name: /流向演示/ })).toHaveCount(0)
  await page.getByRole('link', { name: '浏览示例', exact: true }).click()
  await expect(page.getByRole('heading', { name: '从一个流程开始' })).toBeVisible()
  const preview = page.locator('[data-flow-preview="ready"]')
  const explanation = page.getByRole('main').getByRole('status')
  for (const [name, text] of [
    ['Start', 'World'],
    ['Build Greeting', 'name'],
    ['End', 'Hello, World'],
  ]) {
    const tile = preview.getByRole('button', { name, exact: true })
    await tile.press('Enter')
    await expect(tile).toHaveAttribute('aria-pressed', 'true')
    await expect(explanation).toContainText(text)
  }
})
