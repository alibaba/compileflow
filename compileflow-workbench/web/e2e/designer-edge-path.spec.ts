import { expect, type Locator, type Page, test } from '@playwright/test'

import { exportDesignerXml } from './journey-helpers'

type Model = 'tbbpm' | 'bpmn'
type Point = { x: number; y: number }

function definition(model: Model) {
  const tasks = [
    { id: 'a', name: 'Task A', x: 180 },
    { id: 'b', name: 'Task B', x: 560 },
  ]
  if (model === 'tbbpm') {
    return (
      '<bpm code="edge.path" name="Edge path"><start id="start" g="20,220,32,32"><transition to="a"/></start>' +
      tasks
        .map(
          (task, index) =>
            '<scriptTask id="' +
            task.id +
            '" name="' +
            task.name +
            '" g="' +
            task.x +
            ',190,200,100"><action type="script" language="qlexpress"><code>1</code></action>' +
            (index ? '<transition to="end"/>' : '') +
            '</scriptTask>'
        )
        .join('') +
      '<end id="end" g="920,220,32,32"/></bpm>'
    )
  }
  return (
    '<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI" xmlns:dc="http://www.omg.org/spec/DD/20100524/DC" xmlns:di="http://www.omg.org/spec/DD/20100524/DI" targetNamespace="urn:edge-path">' +
    '<process id="edge.path" name="Edge path" isExecutable="true"><startEvent id="start"/>' +
    tasks
      .map(
        (task) =>
          '<scriptTask id="' +
          task.id +
          '" name="' +
          task.name +
          '" scriptFormat="qlexpress"><script>1</script></scriptTask>'
      )
      .join('') +
    '<endEvent id="end"/><sequenceFlow id="f0" sourceRef="start" targetRef="a"/><sequenceFlow id="f2" sourceRef="b" targetRef="end"/></process>' +
    '<bpmndi:BPMNDiagram id="diagram"><bpmndi:BPMNPlane id="plane" bpmnElement="edge.path">' +
    [
      { id: 'start', x: 20, y: 220, width: 32, height: 32 },
      ...tasks.map((task) => ({ ...task, y: 190, width: 200, height: 100 })),
      { id: 'end', x: 920, y: 220, width: 32, height: 32 },
    ]
      .map(
        (node) =>
          '<bpmndi:BPMNShape id="' +
          node.id +
          '_di" bpmnElement="' +
          node.id +
          '"><dc:Bounds x="' +
          node.x +
          '" y="' +
          node.y +
          '" width="' +
          node.width +
          '" height="' +
          node.height +
          '"/></bpmndi:BPMNShape>'
      )
      .join('') +
    '<bpmndi:BPMNEdge id="f0_di" bpmnElement="f0"><di:waypoint x="52" y="236"/><di:waypoint x="180" y="240"/></bpmndi:BPMNEdge>' +
    '<bpmndi:BPMNEdge id="f2_di" bpmnElement="f2"><di:waypoint x="760" y="240"/><di:waypoint x="920" y="236"/></bpmndi:BPMNEdge>' +
    '</bpmndi:BPMNPlane></bpmndi:BPMNDiagram></definitions>'
  )
}

async function openDefinition(page: Page, model: Model, language: 'zh' | 'en') {
  await page.addInitScript(
    ({ language }) => {
      localStorage.setItem('compileflow:language', language)
      localStorage.setItem('compileflow:theme', language === 'zh' ? 'light' : 'dark')
    },
    { language }
  )
  await page.setViewportSize({ width: 1560, height: 980 })
  await page.goto('/build/designer?source=new&modelType=' + model)
  await expect(page).toHaveURL(/processId=/)
  await expect(page.locator('.x6-graph')).toBeVisible()
  const [chooser] = await Promise.all([
    page.waitForEvent('filechooser'),
    (async () => {
      await page.locator('.header-more-btn').click()
      await page.getByText(/^(导入 XML|Import XML)$/, { exact: true }).click()
    })(),
  ])
  await chooser.setFiles({
    name: 'edge-path.' + (model === 'tbbpm' ? 'bpm' : 'bpmn'),
    mimeType: 'application/xml',
    buffer: Buffer.from(definition(model)),
  })
  await expect(page.locator('.x6-node')).toHaveCount(4)
  await expect(page.locator('.x6-edge')).toHaveCount(2)
  await page.getByRole('button', { name: /^(适应画布|Fit to canvas)$/ }).click()
}

async function createConnection(page: Page) {
  const previous = await page
    .locator('.x6-edge')
    .evaluateAll((edges) => edges.map((edge) => edge.getAttribute('data-cell-id')))
  await page.getByRole('button', { name: /^(连接节点|Connect nodes)/ }).click()
  const dialog = page.getByRole('dialog', { name: /^(创建连接|Create connection)$/ })
  await expect(dialog).toBeVisible()
  await expect(dialog).not.toHaveClass(/ant-zoom-appear/)
  const dropdown = page.locator('.ant-select-dropdown:visible')
  const source = dialog.getByRole('combobox').nth(0)
  await source.fill('Task A')
  await dropdown.locator('.ant-select-item-option').filter({ hasText: 'Task A' }).click()
  await expect(dropdown).toHaveCount(0)
  const target = dialog.getByRole('combobox').nth(1)
  await target.fill('Task B')
  await dropdown.locator('.ant-select-item-option').filter({ hasText: 'Task B' }).click()
  await expect(dropdown).toHaveCount(0)
  await dialog.getByRole('button', { name: /^(创\s*建|Create)$/ }).click()
  await expect(dialog).toBeHidden()
  await expect(page.locator('.x6-edge')).toHaveCount(3)
  const ids = await page
    .locator('.x6-edge')
    .evaluateAll((edges) => edges.map((edge) => edge.getAttribute('data-cell-id')!))
  const id = ids.find((candidate) => !previous.includes(candidate))!
  expect(id).toBeTruthy()
  return page.locator('.x6-edge[data-cell-id="' + id + '"]')
}

async function pointOnPath(edge: Locator, ratios = [0.5, 0.3, 0.7, 0.15, 0.85]) {
  return edge.evaluate((element, candidates) => {
    const path = element.querySelector('path') as SVGPathElement
    for (const ratio of candidates) {
      const point = path
        .getPointAtLength(path.getTotalLength() * ratio)
        .matrixTransform(path.getScreenCTM()!)
      const hit = document.elementFromPoint(point.x, point.y)
      const sameCanvas = hit?.closest('svg') === element.closest('svg')
      const sameEdge =
        hit?.closest('[data-cell-id]')?.getAttribute('data-cell-id') ===
        element.getAttribute('data-cell-id')
      const routeSurface = Boolean(
        hit && (element.contains(hit) || hit.matches('.x6-edge-tool-vertex-path'))
      )
      if (sameCanvas && sameEdge && routeSurface) return { x: point.x, y: point.y }
    }
    return null
  }, ratios)
}

async function selectConnection(page: Page, edge: Locator) {
  const point = await pointOnPath(edge)
  expect(point, 'the actual connection path has a visible pointer target').not.toBeNull()
  await page.mouse.click(point!.x, point!.y)
  await expect(edge).toHaveClass(/x6-edge-selected/)
  await expect(page.locator('.edge-info-block')).toContainText('Task A')
}

async function waypoints(page: Page, xml: string): Promise<Point[]> {
  return page.evaluate((source) => {
    const document = new DOMParser().parseFromString(source, 'application/xml')
    const flow = Array.from(document.getElementsByTagNameNS('*', 'sequenceFlow')).find(
      (element) =>
        element.getAttribute('sourceRef') === 'a' && element.getAttribute('targetRef') === 'b'
    )
    if (flow) {
      const geometry = Array.from(document.getElementsByTagNameNS('*', 'BPMNEdge')).find(
        (element) => element.getAttribute('bpmnElement') === flow.getAttribute('id')
      )!
      return Array.from(geometry.getElementsByTagNameNS('*', 'waypoint'))
        .slice(1, -1)
        .map((point) => ({
          x: Number(point.getAttribute('x')),
          y: Number(point.getAttribute('y')),
        }))
    }
    const transition = Array.from(document.getElementsByTagName('transition')).find(
      (element) =>
        element.parentElement?.getAttribute('id') === 'a' && element.getAttribute('to') === 'b'
    )!
    const metadata = Array.from(transition.childNodes).find(
      (node) => node.nodeType === 7 && node.nodeName === 'workbench-edge'
    ) as ProcessingInstruction | undefined
    return metadata ? (JSON.parse(metadata.data).waypoints ?? []) : []
  }, xml)
}

async function undo(page: Page, expected: string) {
  await page.getByRole('button', { name: /^(撤销|Undo)/ }).click()
  expect(await exportDesignerXml(page)).toBe(expected)
}

async function redo(page: Page, expected: string) {
  await page.getByRole('button', { name: /^(重做|Redo)/ }).click()
  expect(await exportDesignerXml(page)).toBe(expected)
}

async function save(page: Page) {
  await page
    .getByRole('button', { name: /^(保存|已保存|Save|Saved)(?:\s|\(|$)/ })
    .first()
    .click()
  await expect(page.getByRole('button', { name: /^(已保存|Saved)$/, exact: true })).toBeVisible()
}

for (const [model, language] of [
  ['tbbpm', 'zh'],
  ['bpmn', 'en'],
] as const) {
  test(
    model + ': a new connection supports bend editing, atomic history and saved recovery',
    async ({ page }) => {
      test.setTimeout(100_000)
      const errors: string[] = []
      page.on('pageerror', (error) => errors.push(error.message))
      try {
        await openDefinition(page, model, language)
        const edge = await createConnection(page)
        const name = page.getByRole('textbox', { name: /^(连线名称|Connection name)$/ })
        await name.fill('Review route')
        await name.press('Tab')
        const initial = await exportDesignerXml(page)
        expect(await waypoints(page, initial)).toEqual([])
        await selectConnection(page, edge)
        expect(await exportDesignerXml(page)).toBe(initial)

        const add = page.getByRole('button', { name: /^(添加折点|Add bend point)$/ })
        const reset = page.getByRole('button', { name: /^(重置路径|Reset path)$/ })
        await expect(add).toBeVisible()
        await expect(reset).toBeDisabled()
        await add.click()
        const handles = page.locator('circle.x6-edge-tool-vertex')
        await expect(handles).toHaveCount(1)
        const added = await exportDesignerXml(page)
        expect(await waypoints(page, added)).toHaveLength(1)
        await undo(page, initial)
        await redo(page, added)

        const handle = await handles.first().boundingBox()
        expect(handle).not.toBeNull()
        await page.mouse.move(handle!.x + handle!.width / 2, handle!.y + handle!.height / 2)
        await page.mouse.down()
        await page.mouse.move(handle!.x + handle!.width / 2, handle!.y + handle!.height / 2 - 85, {
          steps: 14,
        })
        await page.mouse.up()
        const moved = await exportDesignerXml(page)
        expect(await waypoints(page, moved)).not.toEqual(await waypoints(page, added))
        await undo(page, added)
        await redo(page, moved)

        await add.click()
        await expect(handles).toHaveCount(2)
        const twice = await exportDesignerXml(page)
        const points = await waypoints(page, twice)
        expect(points).toHaveLength(2)
        expect(points[0]).not.toEqual(points[1])
        await undo(page, moved)
        await redo(page, twice)

        const insertion = await pointOnPath(edge, [0.72, 0.28, 0.85, 0.15])
        expect(insertion).not.toBeNull()
        await page.keyboard.down('Shift')
        await page.mouse.move(insertion!.x, insertion!.y)
        await page.mouse.down()
        await page.mouse.move(insertion!.x + 24, insertion!.y - 36, { steps: 12 })
        await page.mouse.up()
        await page.keyboard.up('Shift')
        await expect(handles).toHaveCount(3)
        const shifted = await exportDesignerXml(page)
        expect(await waypoints(page, shifted)).toHaveLength(3)
        await undo(page, twice)
        await redo(page, shifted)

        await handles.nth(1).dblclick()
        await expect(handles).toHaveCount(2)
        const removed = await exportDesignerXml(page)
        expect(await waypoints(page, removed)).toHaveLength(2)
        await undo(page, shifted)
        await redo(page, removed)

        await reset.click()
        await expect(handles).toHaveCount(0)
        const cleared = await exportDesignerXml(page)
        expect(await waypoints(page, cleared)).toEqual([])
        await expect(reset).toBeDisabled()
        await undo(page, removed)
        await redo(page, cleared)
        await undo(page, removed)
        await save(page)
        await page.reload()
        await expect(page.locator('.x6-edge')).toHaveCount(3)
        expect(await exportDesignerXml(page)).toBe(removed)
        await selectConnection(page, page.locator('.x6-edge').filter({ hasText: 'Review route' }))
        await page.screenshot({
          path: test.info().outputPath('connection-path.png'),
          fullPage: true,
        })
        const layout: Array<{ width: number; contentWidth: number; scrollWidth: number }> = []
        for (const width of [390, 320, 768]) {
          await page.setViewportSize({ width, height: 980 })
          // ResizeObserver collapses the inspector only on entry to the compact layout.
          if (width === 390) {
            await page
              .getByRole('button', { name: /^(展开属性面板|Expand properties panel)$/ })
              .click()
          }
          await add.scrollIntoViewIfNeeded()
          await expect(add).toBeVisible()
          await expect(reset).toBeVisible()
          const content = page.locator('.right-panel-content')
          await expect
            .poll(() => content.evaluate((element) => element.scrollWidth - element.clientWidth))
            .toBeLessThanOrEqual(2)
          layout.push(
            await content.evaluate(
              (element, width) => ({
                width,
                contentWidth: element.clientWidth,
                scrollWidth: element.scrollWidth,
              }),
              width
            )
          )
          if (width === 320)
            await page.screenshot({
              path: test.info().outputPath('connection-path-narrow.png'),
              fullPage: true,
            })
        }
        await test.info().attach('path-controls-layout', {
          body: JSON.stringify(layout),
          contentType: 'application/json',
        })
        expect(await exportDesignerXml(page)).toBe(removed)
        expect(errors).toEqual([])
      } finally {
        await test.info().attach('raw-page-errors', {
          body: JSON.stringify(errors),
          contentType: 'application/json',
        })
      }
    }
  )

  test(
    model + ': focused connection text is protected before blur and saved by the keyboard',
    async ({ page }) => {
      test.setTimeout(75_000)
      const errors: string[] = []
      page.on('pageerror', (error) => errors.push(error.message))
      try {
        await openDefinition(page, model, language)
        await createConnection(page)
        await save(page)
        const name = page.getByRole('textbox', { name: /^(连线名称|Connection name)$/ })
        await name.fill('Pending route')
        await expect(name).toBeFocused()
        const beforeUnload = await page.evaluate(() => {
          const event = new Event('beforeunload', { cancelable: true })
          const allowed = window.dispatchEvent(event)
          return { prevented: event.defaultPrevented, allowed }
        })
        expect(beforeUnload).toEqual({ prevented: true, allowed: false })

        const dialogPromise = page.waitForEvent('dialog')
        // A cancelled reload has no navigation commit to await.
        const navigation = page.evaluate(() => window.location.reload())
        const dialog = await dialogPromise
        expect(dialog.type()).toBe('beforeunload')
        await dialog.dismiss()
        await navigation
        await expect(name).toHaveValue('Pending route')
        await name.press('ControlOrMeta+s')
        await expect(page.getByRole('button', { name: /^(已保存|Saved)$/ })).toBeVisible()
        const persisted = await exportDesignerXml(page)
        expect(persisted).toContain('Pending route')
        const afterSave = await page.evaluate(() => {
          const event = new Event('beforeunload', { cancelable: true })
          return window.dispatchEvent(event)
        })
        expect(afterSave).toBe(true)
        await page.reload()
        await expect(page.locator('.x6-edge')).toHaveCount(3)
        expect(await exportDesignerXml(page)).toBe(persisted)
        await selectConnection(page, page.locator('.x6-edge').filter({ hasText: 'Pending route' }))
        await expect(
          page.getByRole('textbox', { name: /^(连线名称|Connection name)$/ })
        ).toHaveValue('Pending route')
        expect(errors).toEqual([])
      } finally {
        await test.info().attach('raw-page-errors', {
          body: JSON.stringify(errors),
          contentType: 'application/json',
        })
      }
    }
  )

  test(
    model + ': undo during a bend drag keeps the canvas and later edits working',
    async ({ page }) => {
      test.setTimeout(75_000)
      const errors: string[] = []
      page.on('pageerror', (error) => errors.push(error.message))
      try {
        await openDefinition(page, model, language)
        const edge = await createConnection(page)
        const add = page.getByRole('button', { name: /^(添加折点|Add bend point)$/ })
        const handles = page.locator('circle.x6-edge-tool-vertex')
        await add.click()
        await expect(handles).toHaveCount(1)
        const one = await exportDesignerXml(page)
        await add.click()
        await expect(handles).toHaveCount(2)

        const handle = await handles.first().boundingBox()
        expect(handle).not.toBeNull()
        await page.mouse.move(handle!.x + handle!.width / 2, handle!.y + handle!.height / 2)
        await page.mouse.down()
        await page.mouse.move(handle!.x + handle!.width / 2, handle!.y + handle!.height / 2 - 65, {
          steps: 12,
        })
        await page.keyboard.press('ControlOrMeta+z')
        await expect(handles).toHaveCount(1)
        await page.mouse.up()
        const edgeId = await edge.getAttribute('data-cell-id')
        const edgeTools = page.locator('.x6-edge-tools[data-cell-id="' + edgeId + '"]')
        await expect(edgeTools.locator('[data-tool-name="source-arrowhead"]')).toBeVisible()
        await expect(edgeTools.locator('[data-tool-name="target-arrowhead"]')).toBeVisible()
        expect(await exportDesignerXml(page)).toBe(one)

        // Rebuilding a dragged handle must also restore ordinary graph input.
        const task = page.locator('.x6-node[data-cell-id="a"]')
        await task.click()
        await expect(task).toHaveClass(/x6-node-selected/)
        await selectConnection(page, edge)
        const remaining = await handles.first().boundingBox()
        expect(remaining).not.toBeNull()
        await page.mouse.move(
          remaining!.x + remaining!.width / 2,
          remaining!.y + remaining!.height / 2
        )
        await page.mouse.down()
        await page.mouse.move(
          remaining!.x + remaining!.width / 2 + 30,
          remaining!.y + remaining!.height / 2 - 80,
          { steps: 12 }
        )
        await page.mouse.up()
        const moved = await exportDesignerXml(page)
        const beforePoints = await waypoints(page, one)
        const afterPoints = await waypoints(page, moved)
        expect(afterPoints).not.toEqual(beforePoints)
        await undo(page, one)
        await redo(page, moved)
        await save(page)
        await page.reload()
        await expect(page.locator('.x6-edge')).toHaveCount(3)
        expect(await exportDesignerXml(page)).toBe(moved)
        await test.info().attach('interrupted-drag-geometry', {
          body: JSON.stringify({ beforePoints, afterPoints }),
          contentType: 'application/json',
        })
        await page.screenshot({
          path: test.info().outputPath('interrupted-bend-recovered.png'),
          fullPage: true,
        })
        expect(errors).toEqual([])
      } finally {
        await test.info().attach('raw-page-errors', {
          body: JSON.stringify(errors),
          contentType: 'application/json',
        })
      }
    }
  )
}
