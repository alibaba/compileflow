import { writeFile } from 'node:fs/promises'

import { expect, type Locator, type Page, test, type TestInfo } from '@playwright/test'

const models = [
  { type: 'tbbpm', template: 'tpl-4', task: '自动任务' },
  { type: 'bpmn', template: 'tpl-1', task: '服务任务' },
] as const

async function openDesigner(page: Page, model: (typeof models)[number]) {
  await page.goto(
    `/build/designer?modelType=${model.type}&source=template&templateId=${model.template}`
  )
  await expect(page.locator('.x6-node')).toHaveCount(2, { timeout: 20_000 })
}

async function recordNode(testInfo: TestInfo, node: Locator, name: string) {
  const domPath = testInfo.outputPath(`${name}-dom.json`)
  await writeFile(
    domPath,
    JSON.stringify(
      await node.evaluate((element) => ({
        markup: element.innerHTML,
        selected: element.classList.contains('x6-node-selected'),
        highlights: [...element.querySelectorAll('.x6-highlight-stroke')].map((path) => ({
          stroke: getComputedStyle(path).stroke,
          strokeWidth: getComputedStyle(path).strokeWidth,
          path: path.getAttribute('d'),
        })),
      })),
      null,
      2
    )
  )
  await testInfo.attach(`${name}-dom`, { path: domPath, contentType: 'application/json' })
  const canvasPath = testInfo.outputPath(`${name}-canvas.png`)
  await node.page().locator('.x6-graph-scroller').screenshot({ path: canvasPath })
  await testInfo.attach(`${name}-canvas`, { path: canvasPath, contentType: 'image/png' })
}

async function expectVisibleOutline(node: Locator, color: string) {
  const outline = node.locator(':scope > .x6-highlight-stroke')
  await expect(outline).toHaveCount(1)
  await expect(outline).toBeVisible()
  await expect(outline).toHaveAttribute('stroke', color)
  await expect(outline).toHaveCSS('stroke-width', '2px')
  const rendered = await outline.evaluate((element) => ({
    stroke: getComputedStyle(element).stroke,
    width: element.getBoundingClientRect().width,
    height: element.getBoundingClientRect().height,
  }))
  expect(rendered.stroke).not.toMatch(/^(none|transparent|rgba\(0, 0, 0, 0\))$/)
  expect(rendered.width).toBeGreaterThan(0)
  expect(rendered.height).toBeGreaterThan(0)
}

for (const model of models) {
  test(`${model.type} validation outlines real React nodes and clears only its overlay`, async ({
    page,
  }, testInfo) => {
    await openDesigner(page, model)
    const paletteItem = page.locator('.drag-palette-item').filter({ hasText: model.task }).first()
    await paletteItem.focus()
    await page.keyboard.press('Enter')
    await expect(page.locator('.x6-node')).toHaveCount(3)

    const task = page.locator('.x6-node').filter({ hasText: model.task }).first()
    const nodeId = await task.getAttribute('data-cell-id')
    expect(nodeId).toBeTruthy()
    await expect(task).toHaveClass(/x6-node-selected/)
    const originalContent = await task.locator('foreignObject').innerHTML()

    await page.locator('.right-panel-tabs').getByText('验证', { exact: true }).click()
    await page.locator('.validation-issue-item').filter({ hasText: nodeId! }).first().click()
    await recordNode(testInfo, task, 'validation')
    await expectVisibleOutline(task, 'var(--color-error, #ff4d4f)')

    // Switching panels removes the validation overlay while preserving node graphics and selection.
    await page.locator('.right-panel-tabs').getByText('调试', { exact: true }).click()
    await expect(task.locator('.x6-highlight-stroke')).toHaveCount(0)
    await expect(task).toHaveClass(/x6-node-selected/)
    expect(await task.locator('foreignObject').innerHTML()).toBe(originalContent)
  })

  test(`${model.type} breakpoint outlines move and reset without altering node graphics`, async ({
    page,
  }, testInfo) => {
    await openDesigner(page, model)
    const start = page.locator('.x6-node').filter({ hasText: 'Start' })
    const end = page.locator('.x6-node').filter({ hasText: 'End' })
    await start.click()
    const originalStart = await start.locator('foreignObject').innerHTML()
    const originalEnd = await end.locator('foreignObject').innerHTML()
    await start.click({ button: 'right' })
    await page.getByRole('menuitem', { name: '设置断点' }).click()
    const debuggerPanel = page.locator('.flow-debugger-panel')
    await debuggerPanel.getByRole('button', { name: /开始$/ }).click()
    await expect(debuggerPanel.getByText('已暂停', { exact: true })).toBeVisible()
    await recordNode(testInfo, start, 'breakpoint')
    await expectVisibleOutline(start, 'var(--color-primary, #6b57ff)')

    await debuggerPanel.getByRole('button', { name: /单步$/ }).click()
    await expect(start.locator('.x6-highlight-stroke')).toHaveCount(0)
    await expectVisibleOutline(end, 'var(--color-primary, #6b57ff)')
    await debuggerPanel.getByRole('button', { name: /重置$/ }).click()
    await expect(page.locator('.x6-node .x6-highlight-stroke')).toHaveCount(0)
    await expect(start).toHaveClass(/x6-node-selected/)
    expect(await start.locator('foreignObject').innerHTML()).toBe(originalStart)
    expect(await end.locator('foreignObject').innerHTML()).toBe(originalEnd)

    // A new breakpoint run must not leave a second overlay behind after a panel transition.
    await debuggerPanel.getByRole('button', { name: /开始$/ }).click()
    await expectVisibleOutline(start, 'var(--color-primary, #6b57ff)')
    await page.mouse.move(0, 0)
    await expect(page.getByRole('tooltip').filter({ hasText: '开始执行' })).toBeHidden()
    await page.locator('.right-panel-tabs').getByText('验证', { exact: true }).click()
    await expect(page.locator('.x6-node .x6-highlight-stroke')).toHaveCount(0)
  })
}
