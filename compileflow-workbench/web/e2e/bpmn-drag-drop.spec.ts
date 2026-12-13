import { expect, type Locator, type Page, test } from '@playwright/test'

import { exportDesignerXml } from './journey-helpers'
import { expectTaskScriptSource, replaceMonacoText } from './monaco-test-helpers'

const DESIGNER_URL = '/build/designer?modelType=bpmn'
const TIMEOUT = 20_000

const NODE_VISUALS: Record<string, { className: string; width: number; height: number }> = {
  流程开始: { className: 'bpmn-start-event', width: 36, height: 36 },
  流程结束: { className: 'bpmn-end-event', width: 36, height: 36 },
  服务任务: { className: 'bpmn-service-task', width: 100, height: 80 },
  脚本任务: { className: 'bpmn-script-task', width: 100, height: 80 },
  接收任务: { className: 'bpmn-receive-task', width: 100, height: 80 },
  排他网关: { className: 'bpmn-exclusive-gateway', width: 50, height: 50 },
  并行网关: { className: 'bpmn-parallel-gateway', width: 50, height: 50 },
  包容网关: { className: 'bpmn-inclusive-gateway', width: 50, height: 50 },
  调用活动: { className: 'bpmn-call-activity', width: 140, height: 100 },
  嵌入式子流程: { className: 'bpmn-sub-process', width: 320, height: 220 },
}

async function getPaletteItem(page: Page, label: string) {
  const item = page.locator('.drag-palette-item').filter({ hasText: label }).first()
  if (!(await item.isVisible())) {
    await page.locator('.ant-collapse-header').filter({ hasText: '组合' }).click()
  }
  await expect(item).toBeVisible({ timeout: TIMEOUT })
  await item.scrollIntoViewIfNeeded()
  return item
}

async function dragToCanvas(page: Page, item: Locator) {
  const canvas = page.locator('.bpmn-canvas-wrapper, .x6-graph').first()
  const canvasBox = await canvas.boundingBox()
  expect(canvasBox).toBeTruthy()
  await item.hover()
  await page.mouse.down()
  await page.waitForTimeout(100)
  await page.mouse.move(
    canvasBox!.x + Math.min(canvasBox!.width * 0.4, 420),
    canvasBox!.y + canvasBox!.height * 0.55,
    { steps: 24 }
  )
  await page.waitForTimeout(100)
  await page.mouse.up()
}

async function gotoBpmnDesigner(page: Page) {
  await page.goto(DESIGNER_URL)
  await page.waitForLoadState('networkidle')
  await expect(page.locator('.bpmn-designer-left-sider')).toBeVisible({ timeout: TIMEOUT })
  await page.waitForSelector('.x6-graph', { timeout: TIMEOUT })
}

async function selectOption(page: Page, label: string, option: string) {
  await page.getByRole('combobox', { name: label }).click()
  const dropdown = page.locator('.ant-select-dropdown:visible')
  await expect(dropdown).not.toHaveClass(/ant-slide-up-(appear|enter)/)
  await dropdown.locator('.ant-select-item-option').filter({ hasText: option }).click()
  await expect(dropdown).toBeHidden()
}

async function fillScriptSource(page: Page, source: string) {
  const editor = page
    .locator('.monaco-editor')
    .filter({ has: page.getByRole('textbox', { name: '源码' }) })
  await replaceMonacoText(editor, source)
  await expect(page.locator('.monaco-editor .view-lines')).toContainText(source)
}

async function exerciseSpecificProperties(page: Page, label: string) {
  switch (label) {
    case '服务任务':
      await page.getByRole('textbox', { name: 'Java 类名' }).fill('com.example.PaymentService')
      await expect(page.getByRole('textbox', { name: 'Java 类名' })).toHaveValue(
        'com.example.PaymentService'
      )
      break
    case '脚本任务':
      await page.getByRole('combobox', { name: '语言' }).fill('qlexpress')
      await fillScriptSource(page, 'result = amount;')
      await fillScriptSource(page, 'result = amount + 1;')
      break
    case '接收任务':
      await page.getByRole('combobox', { name: '消息 ID（messageRef）' }).fill('payment_received')
      await page.getByRole('combobox', { name: '消息 ID（messageRef）' }).press('Tab')
      await page.getByRole('textbox', { name: '运行时事件名' }).fill('payment.received')
      await expect(page.getByRole('textbox', { name: '运行时事件名' })).toHaveValue(
        'payment.received'
      )
      break
    case '排他网关':
    case '包容网关':
      await expect(page.getByRole('combobox', { name: '默认分支' })).toBeVisible()
      break
    case '并行网关':
      await expect(page.getByRole('combobox', { name: '网关方向声明' })).toBeVisible()
      break
    case '调用活动':
      await page.getByRole('textbox', { name: '被调用元素（calledElement）' }).fill('child.flow')
      await selectOption(page, '目标类型', '精确版本')
      await page.getByRole('textbox', { name: '子流程固定版本' }).fill('3.0.0')
      await expect(page.getByRole('textbox', { name: '子流程固定版本' })).toHaveValue('3.0.0')
      break
    case '嵌入式子流程':
      await expect(page.getByRole('combobox', { name: '直属子节点' })).toBeVisible()
      await selectOption(page, '循环模式', '标准 while/do-while 循环')
      await page.getByRole('textbox', { name: '循环条件表达式' }).fill('remaining > 0')
      await page.getByRole('spinbutton', { name: '最大迭代次数' }).fill('5')
      await expect(page.getByRole('textbox', { name: '循环条件表达式' })).toHaveValue(
        'remaining > 0'
      )
      break
  }
}

async function exerciseBpmnNode(page: Page, label: string) {
  const paletteItem = await getPaletteItem(page, label)

  const graphNodes = page.locator('.x6-node')
  const initialCount = await graphNodes.count()
  await expect(paletteItem).toBeEnabled({ timeout: TIMEOUT })
  await paletteItem.focus()
  await page.keyboard.press('Enter')
  await expect(graphNodes).toHaveCount(initialCount + 1, { timeout: TIMEOUT })

  const createdNode = graphNodes.last()
  const surface = createdNode.locator('.bpmn-node')
  await expect(surface).toBeVisible({ timeout: TIMEOUT })
  const expectedVisual = NODE_VISUALS[label]
  await expect(createdNode.locator(`.${expectedVisual.className}`)).toBeVisible()
  await expect(createdNode.locator('.tbbpm-node')).toHaveCount(0)
  await expect(surface.locator('svg')).toBeVisible()
  const visualCoverage = await createdNode.evaluate((cell) => {
    const nodeSurface = cell.querySelector<HTMLElement>('.bpmn-node')
    const foreignObject = cell.querySelector<SVGForeignObjectElement>('foreignObject')
    if (!nodeSurface || !foreignObject) return { width: 0, height: 0 }
    const cellBox = foreignObject.getBoundingClientRect()
    const surfaceBox = nodeSurface.getBoundingClientRect()
    return {
      width: surfaceBox.width / cellBox.width,
      height: surfaceBox.height / cellBox.height,
    }
  })
  expect(visualCoverage.width).toBeGreaterThan(0.9)
  expect(visualCoverage.height).toBeGreaterThan(0.9)
  const cellSize = await createdNode.locator('foreignObject').evaluate((foreignObject) => ({
    width: Number(foreignObject.getAttribute('width')),
    height: Number(foreignObject.getAttribute('height')),
  }))
  expect(cellSize).toEqual({ width: expectedVisual.width, height: expectedVisual.height })

  const panel = page.locator('.bpmn-designer-right-sider')
  const tabs = panel.getByRole('tab')
  const hasTypeProperties = label !== '流程开始' && label !== '流程结束'
  const hasLinksTab = hasTypeProperties && !label.endsWith('网关')
  await expect(tabs).toHaveCount(hasLinksTab ? 3 : hasTypeProperties ? 2 : 1, { timeout: TIMEOUT })
  const links = panel.getByRole('tab', { name: '流向', exact: true })
  await expect(links).toHaveCount(hasLinksTab ? 1 : 0)
  const general = panel.getByRole('tab', { name: '通用', exact: true })
  if (hasTypeProperties) {
    await expect(tabs.nth(1)).toHaveAttribute('aria-selected', 'true')
    await expect(panel.getByRole('tabpanel')).not.toBeEmpty()
    await exerciseSpecificProperties(page, label)
    if (hasLinksTab) {
      await links.click()
      await expect(panel.getByRole('tabpanel')).toHaveText('还没有与此节点相连的连线。')
    }
    await general.click()
  }
  await expect(general).toHaveAttribute('aria-selected', 'true')

  const editedName = `${label}已编辑`
  await page.getByRole('textbox', { name: '节点名称' }).fill(editedName)
  await expect(createdNode).toContainText(editedName)
  return createdNode.getAttribute('data-cell-id')
}

async function assertScriptPersistence(page: Page, nodeId: string | null) {
  if (!nodeId) throw new Error('The created script task has no node ID')
  const xml = await exportDesignerXml(page)
  await expectTaskScriptSource(page, xml, 'result = amount + 1;', nodeId)
  const save = page.getByRole('button', { name: /^(?:保存(?:\s*\*)?|已保存)$/ })
  if (await save.isEnabled()) await save.click()
  await expect(page.getByRole('button', { name: '已保存', exact: true })).toBeVisible({
    timeout: TIMEOUT,
  })
  await page.reload()
  await expect(page.locator('.x6-graph')).toBeVisible({ timeout: TIMEOUT })
  const savedXml = await exportDesignerXml(page)
  await expectTaskScriptSource(page, savedXml, 'result = amount + 1;', nodeId)
}

test.describe('BPMN palette node creation', () => {
  test.beforeEach(async ({ page }) => {
    await gotoBpmnDesigner(page)
  })

  test('palette items are keyboard-accessible node creation controls', async ({ page }) => {
    const serviceTask = page.locator('.drag-palette-item').filter({ hasText: '服务任务' }).first()
    await expect(serviceTask).toBeVisible()
    await expect(serviceTask).toBeEnabled({ timeout: TIMEOUT })
    await expect(serviceTask).toHaveJSProperty('tagName', 'BUTTON')
    expect(await serviceTask.evaluate((element) => element.tabIndex)).toBe(0)
    await expect(serviceTask).toHaveAttribute('aria-label', /服务任务/)
    const cursor = await serviceTask.evaluate((el) => window.getComputedStyle(el).cursor)
    expect(cursor).toBe('grab')
  })

  test('pressing Enter on a palette item creates a persisted BPMN node', async ({ page }) => {
    const serviceTask = page.locator('.drag-palette-item').filter({ hasText: '服务任务' }).first()
    const graphNodes = page.locator('.x6-node')
    const beforeCount = await graphNodes.count()

    await expect(serviceTask).toBeEnabled({ timeout: TIMEOUT })
    await serviceTask.focus()
    await page.keyboard.press('Enter')

    await expect(graphNodes).toHaveCount(beforeCount + 1, { timeout: TIMEOUT })
    await expect(page.locator('.x6-node').filter({ hasText: '服务任务' }).first()).toBeVisible()
    await expect(page.getByRole('tab', { name: /通用|General/i })).toBeVisible({
      timeout: TIMEOUT,
    })
  })

  const nodeLabels = [
    '流程开始',
    '流程结束',
    '服务任务',
    '脚本任务',
    '接收任务',
    '排他网关',
    '并行网关',
    '包容网关',
    '调用活动',
    '嵌入式子流程',
  ] as const

  for (const label of nodeLabels) {
    test(`${label}节点渲染、选中并支持属性编辑`, async ({ page }) => {
      if (label === '脚本任务') {
        test.setTimeout(90_000)
        const nodeId = await test.step(
          'create, select and edit the script node within the original budget',
          () => exerciseBpmnNode(page, label),
          { timeout: 30_000 }
        )
        await assertScriptPersistence(page, nodeId)
      } else {
        await exerciseBpmnNode(page, label)
      }
    })

    test(`${label}节点鼠标点击与拖拽均只创建一次`, async ({ page }) => {
      const graphNodes = page.locator('.x6-node')
      const item = await getPaletteItem(page, label)
      const initialCount = await graphNodes.count()
      const matchingNodes = graphNodes.filter({ hasText: label })
      const initialMatchingCount = await matchingNodes.count()

      await dragToCanvas(page, item)
      await expect(graphNodes).toHaveCount(initialCount + 1, { timeout: TIMEOUT })
      await expect(matchingNodes).toHaveCount(initialMatchingCount + 1)
      await expect(matchingNodes.last()).toHaveAttribute('data-cell-id', /^node_[\w-]+$/)

      await item.click()
      await expect(graphNodes).toHaveCount(initialCount + 2, { timeout: TIMEOUT })
      await expect(matchingNodes).toHaveCount(initialMatchingCount + 2)
      await expect(matchingNodes.last()).toHaveAttribute('data-cell-id', /^node_[\w-]+$/)
    })
  }

  test('canvas renders the X6 grid layer used as the placement guide', async ({ page }) => {
    await expect(page.locator('.bpmn-canvas-wrapper, .bpmn-canvas').first()).toBeVisible()
    await expect(page.locator('.x6-graph-svg').first()).toBeVisible()
    await expect(page.locator('.x6-graph-grid').first()).toBeVisible()
  })
})
