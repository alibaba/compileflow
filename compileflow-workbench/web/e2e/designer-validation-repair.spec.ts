import { expect, type Locator, type Page, test } from '@playwright/test'

import { assertNoPageErrors, exportDesignerXml, trackErrors } from './journey-helpers'

type Model = 'tbbpm' | 'bpmn'

function fixture(model: Model) {
  if (model === 'tbbpm') {
    return (
      '<bpm code="validation.repair" name="Validation repair">' +
      '<var name="amount" dataType="java.lang.Integer" inOutType="param"/>' +
      '<start id="start" g="80,160,40,40"><transition to="decision"/></start>' +
      '<exclusive id="decision" name="Decision" g="3100,150,60,60">' +
      '<transition to="review" name="Repair route" condition="amount = 1"/>' +
      '<transition to="end"/></exclusive>' +
      '<scriptTask id="review" name="Review" g="3380,150,150,56">' +
      '<action type="script" language="java"><code>return;</code></action><transition to="end"/></scriptTask>' +
      '<end id="end" g="3100,460,40,40"/></bpm>'
    )
  }
  return (
    '<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" ' +
    'xmlns:cf="http://www.compileflow.org" xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI" ' +
    'xmlns:dc="http://www.omg.org/spec/DD/20100524/DC" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" targetNamespace="urn:validation:repair">' +
    '<bpmn:process id="validation.repair" name="Validation repair" isExecutable="true">' +
    '<bpmn:extensionElements><cf:var name="amount" dataType="java.lang.Integer" inOutType="param"/></bpmn:extensionElements>' +
    '<bpmn:startEvent id="start"/><bpmn:exclusiveGateway id="decision" name="Decision" default="fallback"/>' +
    '<bpmn:scriptTask id="review" name="Review" scriptFormat="java"><bpmn:script>return;</bpmn:script></bpmn:scriptTask>' +
    '<bpmn:endEvent id="end"/><bpmn:sequenceFlow id="enter" sourceRef="start" targetRef="decision"/>' +
    '<bpmn:sequenceFlow id="route" name="Repair route" sourceRef="decision" targetRef="review">' +
    '<bpmn:conditionExpression xsi:type="bpmn:tFormalExpression" language="java">amount = 1</bpmn:conditionExpression></bpmn:sequenceFlow>' +
    '<bpmn:sequenceFlow id="fallback" sourceRef="decision" targetRef="end"/>' +
    '<bpmn:sequenceFlow id="leave" sourceRef="review" targetRef="end"/></bpmn:process>' +
    '<bpmndi:BPMNDiagram id="diagram"><bpmndi:BPMNPlane id="plane" bpmnElement="validation.repair">' +
    '<bpmndi:BPMNShape id="start_di" bpmnElement="start"><dc:Bounds x="80" y="160" width="36" height="36"/></bpmndi:BPMNShape>' +
    '<bpmndi:BPMNShape id="decision_di" bpmnElement="decision"><dc:Bounds x="3100" y="150" width="50" height="50"/></bpmndi:BPMNShape>' +
    '<bpmndi:BPMNShape id="review_di" bpmnElement="review"><dc:Bounds x="3380" y="150" width="150" height="56"/></bpmndi:BPMNShape>' +
    '<bpmndi:BPMNShape id="end_di" bpmnElement="end"><dc:Bounds x="3100" y="460" width="36" height="36"/></bpmndi:BPMNShape>' +
    '</bpmndi:BPMNPlane></bpmndi:BPMNDiagram></bpmn:definitions>'
  )
}

async function edgeHit(edge: Locator) {
  return edge.evaluate((element) => {
    for (const path of element.querySelectorAll('path')) {
      const matrix = path.getScreenCTM()
      if (!matrix || !path.getTotalLength()) continue
      for (const fraction of [0.2, 0.35, 0.65, 0.8]) {
        const point = path
          .getPointAtLength(path.getTotalLength() * fraction)
          .matrixTransform(matrix)
        for (const offset of [0, 2, -2, 4, -4]) {
          const x = point.x
          const y = point.y + offset
          if (document.elementFromPoint(x, y)?.closest('.x6-edge') === element) {
            return { x, y }
          }
        }
      }
    }
    return null
  })
}

async function edgeInViewport(edge: Locator) {
  return edge.evaluate((element) => {
    const path = element.querySelector('path')
    const matrix = path?.getScreenCTM()
    const scroller = element.closest('.x6-graph-scroller')
    if (!path || !matrix || !scroller) return false
    const point = path.getPointAtLength(path.getTotalLength() / 2).matrixTransform(matrix)
    const rect = scroller.getBoundingClientRect()
    return (
      point.x >= rect.left && point.x <= rect.right && point.y >= rect.top && point.y <= rect.bottom
    )
  })
}

async function selectStart(page: Page) {
  await page.getByRole('button', { name: '搜索节点（Ctrl+F）' }).click()
  const search = page.getByRole('dialog').filter({ hasText: '搜索节点' })
  await search.getByRole('searchbox', { name: '搜索节点', exact: true }).fill('start')
  await search
    .locator('.node-search-result-item')
    .filter({
      has: page.locator('.node-search-meta-code').filter({ hasText: /^start$/ }),
    })
    .click()
  await expect(search).toBeHidden()
}

for (const model of ['tbbpm', 'bpmn'] as const) {
  test(
    model + ' locates an offscreen invalid edge, resets highlights, repairs and simulates',
    async ({ page }) => {
      test.setTimeout(90_000)
      const errors = trackErrors(page)
      const writes: string[] = []
      // Keep Vite modules such as /src/shared/api/builtInExamples.ts available.
      await page.route(
        (url) => url.pathname.startsWith('/api/'),
        async (route) => {
          if (!['GET', 'HEAD'].includes(route.request().method()))
            writes.push(route.request().method())
          await route.fulfill({ status: 503, contentType: 'application/json', body: '{}' })
        }
      )
      await page.addInitScript(() => localStorage.setItem('compileflow:language', 'zh'))
      await page.setViewportSize({ width: 1440, height: 900 })
      await page.goto('/build/designer?source=new&modelType=' + model)
      await expect(page).toHaveURL(/processId=/)
      await expect(page.locator('.x6-graph')).toBeVisible({ timeout: 25_000 })
      await page.locator('.header-more-btn').click()
      const chooser = page.waitForEvent('filechooser')
      await page.getByText('导入 XML', { exact: true }).click()
      await (
        await chooser
      ).setFiles({
        name: 'validation-repair.' + (model === 'tbbpm' ? 'bpm' : 'bpmn'),
        mimeType: 'application/xml',
        buffer: Buffer.from(fixture(model)),
      })
      await expect(page.locator('.x6-node')).toHaveCount(4)
      await selectStart(page)
      const validate = page.getByRole('button', { name: '验证流程', exact: true })
      await validate.click()
      const panel = page.locator('.validation-result-panel')
      const issue = panel
        .locator('.validation-issue-item')
        .filter({ hasText: 'Java 表达式必须只读' })
      await expect(issue).toHaveCount(1)
      const edgeId = await issue.locator('.issue-connections .ant-tag').innerText()
      const edge = page.locator('.x6-edge[data-cell-id="' + edgeId + '"]')
      await expect(edge).toHaveCount(1)
      await expect.poll(() => edgeInViewport(edge)).toBe(false)
      await issue.focus()
      await issue.press('Enter')
      const highlighted = edge.locator('path[stroke="var(--color-error, #ff4d4f)"]')
      await expect(highlighted).toHaveCount(1)
      await expect.poll(() => edgeInViewport(edge)).toBe(true)
      await expect(issue).toBeFocused()

      await panel.getByRole('button', { name: /重新验证/ }).click()
      await expect(highlighted).toHaveCount(0)
      await expect(issue).toBeVisible()

      await page.setViewportSize({ width: 390, height: 900 })
      const expand = page.getByRole('button', { name: '展开属性面板', exact: true })
      if (await expand.isVisible()) await expand.click()
      await expect(issue).toBeVisible()
      await issue.focus()
      await issue.press('Space')
      await expect(expand).toBeFocused()
      await expect(highlighted).toHaveCount(1)
      await expect.poll(() => edgeInViewport(edge)).toBe(true)
      await test
        .info()
        .attach('mobile-edge-location', { body: await page.screenshot(), contentType: 'image/png' })

      await page.setViewportSize({ width: 1440, height: 900 })
      await expect.poll(() => edgeInViewport(edge)).toBe(true)
      // A neighboring edge overlaps the diagnostic's route; direct inspection must
      // not depend on which SVG path wins hit-testing.
      await expect.poll(() => edgeHit(edge)).toBeNull()
      await validate.click()
      await panel.getByRole('button', { name: '连接线属性', exact: true }).click()
      const condition = page.getByRole('textbox', { name: '条件表达式', exact: true })
      await expect(condition).toHaveValue('amount = 1')
      await condition.fill('amount == 1')
      await condition.press('Tab')
      await validate.click()
      await expect(issue).toHaveCount(0)
      await expect(panel.getByText('本地模型检查通过', { exact: true })).toBeVisible()
      await expect(highlighted).toHaveCount(0)
      await page.getByRole('button', { name: /^保存(?:\s*\*)?$/ }).click()
      await expect(page.getByRole('button', { name: '已保存', exact: true })).toBeVisible()
      const before = await exportDesignerXml(page)
      expect(before).toContain('amount == 1')
      await page.reload()
      await expect(page.locator('.x6-graph')).toBeVisible({ timeout: 25_000 })
      expect(await exportDesignerXml(page)).toBe(before)
      await validate.click()
      await expect(panel.getByText('本地模型检查通过', { exact: true })).toBeVisible()
      await page.getByRole('button', { name: '调试流程', exact: true }).click()
      const debug = page.locator('.flow-debugger-panel')
      await debug
        .getByRole('textbox', { name: '初始变量（JSON）', exact: true })
        .fill('{"amount":0}')
      await debug.getByRole('button', { name: /开始$/ }).click()
      await expect(debug.getByText('已完成', { exact: true })).toBeVisible({ timeout: 20_000 })
      await test
        .info()
        .attach('simulation-completed', { body: await page.screenshot(), contentType: 'image/png' })
      expect(writes).toEqual([])
      await assertNoPageErrors(errors)
    }
  )
}
