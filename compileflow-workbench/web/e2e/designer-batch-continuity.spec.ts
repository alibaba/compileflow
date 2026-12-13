import { expect, type Page, test } from '@playwright/test'

import { assertNoPageErrors, exportDesignerXml, trackErrors } from './journey-helpers'

type Model = 'tbbpm' | 'bpmn'

function definition(model: Model) {
  const tasks = [
    { id: 'a', name: 'First task', x: 180 },
    { id: 'b', name: 'Second task', x: 550 },
  ]
  if (model === 'tbbpm')
    return (
      '<bpm code="batch.continuity" name="Batch continuity">' +
      '<start id="start" g="20,200,32,32"><transition to="a"/></start>' +
      tasks
        .map(
          (task, i) =>
            '<scriptTask id="' +
            task.id +
            '" name="' +
            task.name +
            '" g="' +
            task.x +
            ',170,200,100"><action type="script" language="qlexpress"><code>1</code></action>' +
            '<transition to="' +
            (i ? 'end' : 'b') +
            '">' +
            (i ? '' : '<?workbench-edge {"waypoints":[{"x":420,"y":90},{"x":480,"y":90}]}?>') +
            '</transition></scriptTask>'
        )
        .join('') +
      '<end id="end" g="900,200,32,32"/></bpm>'
    )
  return (
    '<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI" xmlns:dc="http://www.omg.org/spec/DD/20100524/DC" xmlns:di="http://www.omg.org/spec/DD/20100524/DI" targetNamespace="urn:batch">' +
    '<process id="batch.continuity" name="Batch continuity" isExecutable="true"><startEvent id="start"/>' +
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
    '<endEvent id="end"/><sequenceFlow id="f0" sourceRef="start" targetRef="a"/><sequenceFlow id="f1" sourceRef="a" targetRef="b"/><sequenceFlow id="f2" sourceRef="b" targetRef="end"/></process>' +
    '<bpmndi:BPMNDiagram id="diagram"><bpmndi:BPMNPlane id="plane" bpmnElement="batch.continuity">' +
    [
      { id: 'start', x: 20, y: 200, width: 32, height: 32 },
      ...tasks.map((task) => ({ ...task, y: 170, width: 200, height: 100 })),
      { id: 'end', x: 900, y: 200, width: 32, height: 32 },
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
    '<bpmndi:BPMNEdge id="f0_di" bpmnElement="f0"><di:waypoint x="52" y="216"/><di:waypoint x="180" y="220"/></bpmndi:BPMNEdge>' +
    '<bpmndi:BPMNEdge id="f1_di" bpmnElement="f1"><di:waypoint x="380" y="220"/><di:waypoint x="420" y="90"/><di:waypoint x="480" y="90"/><di:waypoint x="550" y="220"/></bpmndi:BPMNEdge>' +
    '<bpmndi:BPMNEdge id="f2_di" bpmnElement="f2"><di:waypoint x="750" y="220"/><di:waypoint x="900" y="216"/></bpmndi:BPMNEdge>' +
    '</bpmndi:BPMNPlane></bpmndi:BPMNDiagram></definitions>'
  )
}

async function geometry(page: Page) {
  const xml = await exportDesignerXml(page)
  return page.evaluate((source) => {
    const document = new DOMParser().parseFromString(source, 'application/xml')
    const positions: Record<string, { x: number; y: number }> = {}
    for (const node of document.querySelectorAll('[g][id]')) {
      const [x, y] = node.getAttribute('g')!.split(',').map(Number)
      positions[node.getAttribute('id')!] = { x, y }
    }
    for (const node of document.getElementsByTagNameNS('*', 'BPMNShape')) {
      const bounds = node.getElementsByTagNameNS('*', 'Bounds')[0]
      positions[node.getAttribute('bpmnElement')!] = {
        x: Number(bounds.getAttribute('x')),
        y: Number(bounds.getAttribute('y')),
      }
    }
    return positions
  }, xml)
}

async function selectPair(page: Page) {
  await page.locator('.x6-node[data-cell-id="a"]').click()
  await page.locator('.x6-node[data-cell-id="b"]').click({ modifiers: ['Control'] })
  await expect(page.locator('.x6-node-selected')).toHaveCount(2)
}

async function selectedIds(page: Page) {
  return page
    .locator('.x6-node-selected')
    .evaluateAll((nodes) => nodes.map((node) => node.getAttribute('data-cell-id')!).sort())
}

for (const [model, language, theme] of [
  ['tbbpm', 'zh', 'light'],
  ['bpmn', 'en', 'dark'],
] as const) {
  test(
    model + ': toggling and copying a group supports continuous batch editing',
    async ({ page }) => {
      test.setTimeout(90_000)
      const errors = trackErrors(page)
      const writes: string[] = []
      page.on('request', (request) => {
        if (
          new URL(request.url()).pathname.startsWith('/api/') &&
          !['GET', 'HEAD', 'OPTIONS'].includes(request.method())
        )
          writes.push(request.method())
      })
      await page.addInitScript(
        ({ language, theme }) => {
          localStorage.setItem('compileflow:language', language)
          localStorage.setItem('compileflow:theme', theme)
        },
        { language, theme }
      )
      await page.setViewportSize({ width: 1560, height: 980 })
      await page.goto('/build/designer?source=new&modelType=' + model)
      await expect(page).toHaveURL(/processId=/)
      await expect(page.locator('.x6-graph')).toBeVisible()
      const [chooser] = await Promise.all([
        page.waitForEvent('filechooser'),
        (async () => {
          await page.locator('.header-more-btn').click()
          await page
            .getByText(language === 'zh' ? '导入 XML' : 'Import XML', { exact: true })
            .click()
        })(),
      ])
      await chooser.setFiles({
        name: 'batch.' + (model === 'tbbpm' ? 'bpm' : 'bpmn'),
        mimeType: 'application/xml',
        buffer: Buffer.from(definition(model)),
      })
      await expect(page.locator('.x6-node')).toHaveCount(4)
      await page.getByRole('button', { name: /^(适应画布|Fit to canvas)$/ }).click()

      await selectPair(page)
      await page.locator('.x6-node[data-cell-id="a"]').click({ modifiers: ['Control'] })
      await expect.poll(() => selectedIds(page)).toEqual(['b'])
      await expect(page.getByRole('textbox', { name: /^(节点名称|Node name)$/ })).toHaveValue(
        'Second task'
      )
      await page.locator('.x6-node[data-cell-id="b"]').click({ modifiers: ['Control'] })
      await expect(page.locator('.x6-node-selected')).toHaveCount(0)
      await expect(page.locator('.studio-flow-overview')).toBeVisible()

      await selectPair(page)
      await page.getByRole('button', { name: /^(创建选中节点的副本|Duplicate selection)/ }).click()
      await expect(page.locator('.x6-node')).toHaveCount(6)
      await expect(page.locator('.x6-node-selected')).toHaveCount(2)
      const copies = await selectedIds(page)
      expect(copies.every((id) => !['a', 'b'].includes(id))).toBe(true)
      const before = await geometry(page)
      const box = await page.locator('.x6-node[data-cell-id="' + copies[0] + '"]').boundingBox()
      expect(box).not.toBeNull()
      const origin = { x: box!.x + box!.width / 2, y: box!.y + box!.height / 2 }
      await page.mouse.move(origin.x, origin.y)
      await page.mouse.down()
      await page.mouse.move(origin.x + 60, origin.y + 80, { steps: 12 })
      await page.mouse.up()
      const moved = await geometry(page)
      const delta = {
        x: moved[copies[0]].x - before[copies[0]].x,
        y: moved[copies[0]].y - before[copies[0]].y,
      }
      expect(Math.abs(delta.x) + Math.abs(delta.y)).toBeGreaterThan(20)
      for (const id of copies)
        expect(moved[id]).toEqual({ x: before[id].x + delta.x, y: before[id].y + delta.y })
      for (const id of ['start', 'a', 'b', 'end']) expect(moved[id]).toEqual(before[id])
      await page.getByRole('button', { name: /^(撤销|Undo)/ }).click()
      expect(await geometry(page)).toEqual(before)
      await page.getByRole('button', { name: /^(重做|Redo)/ }).click()
      expect(await geometry(page)).toEqual(moved)
      await expect(page.locator('.x6-node-selected')).toHaveCount(2)
      await page.getByRole('button', { name: /^(删除选中节点|Delete selection)/ }).click()
      await expect(page.locator('.x6-node')).toHaveCount(4)
      await page.getByRole('button', { name: /^(撤销|Undo)/ }).click()
      await expect(page.locator('.x6-node')).toHaveCount(6)

      await selectPair(page)
      await page.keyboard.press('Control+c')
      await page.keyboard.press('Control+v')
      await expect(page.locator('.x6-node')).toHaveCount(8)
      await expect(page.locator('.x6-node-selected')).toHaveCount(2)
      const firstPaste = await selectedIds(page)
      await page.keyboard.press('Control+v')
      await expect(page.locator('.x6-node')).toHaveCount(10)
      await expect(page.locator('.x6-node-selected')).toHaveCount(2)
      const secondPaste = await selectedIds(page)
      expect(secondPaste.some((id) => firstPaste.includes(id))).toBe(false)
      await page.getByRole('button', { name: /^(删除选中节点|Delete selection)/ }).click()
      await expect(page.locator('.x6-node')).toHaveCount(8)
      for (const id of firstPaste)
        await expect(page.locator('.x6-node[data-cell-id="' + id + '"]')).toBeVisible()
      const savedGeometry = await geometry(page)
      const save = page.locator('.header-save-btn')
      if (await save.isEnabled()) await save.click()
      await expect(save).toHaveText(/^(已保存|Saved)$/)
      await page.reload()
      await expect(page.locator('.x6-node')).toHaveCount(8)
      expect(await geometry(page)).toEqual(savedGeometry)
      await test
        .info()
        .attach('batch-continuity', { body: await page.screenshot(), contentType: 'image/png' })
      await test.info().attach('batch-evidence', {
        body: JSON.stringify({
          copies,
          delta,
          firstPaste,
          secondPaste,
          rawErrors: errors.map((error) => error.message),
          writes,
        }),
        contentType: 'application/json',
      })
      expect(writes).toEqual([])
      await assertNoPageErrors(errors)
    }
  )
}
