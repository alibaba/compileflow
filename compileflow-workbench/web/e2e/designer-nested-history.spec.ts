import { expect, type Page, test } from '@playwright/test'

import { assertNoPageErrors, exportDesignerXml, trackErrors } from './journey-helpers'

test.use({ viewport: { width: 1440, height: 1000 } })

type Model = 'tbbpm' | 'bpmn'

const nestedTbbpm = `
  <bpm code="nested.editing" name="Nested editing">
  <start id="start" name="Root start" g="20,30,32,32">
  <transition to="outer"/>
  </start>
  <while id="outer" name="Outer loop" condition="false" g="180,20,220,120">
  <start id="s1" name="Inner start" g="40,250,32,32">
  <transition to="inner"/>
  </start>
  <subBpm id="inner" name="Review scope" g="210,240,220,120">
  <start id="s2" name="Review start" g="40,530,32,32">
  <transition to="task"/>
  </start>
  <scriptTask id="task" name="Review task" g="220,520,200,100">
  <action type="script" language="qlexpress">
  <code>1</code>
  </action>
  <transition to="e2"/>
  </scriptTask>
  <end id="e2" name="Review end" g="550,540,32,32"/>
  <transition to="e1"/>
  </subBpm>
  <end id="e1" name="Inner end" g="580,270,32,32"/>
  <transition to="end"/>
  </while>
  <end id="end" name="Root end" g="600,40,32,32"/>
  </bpm>
`
const nestedBpmn = `
  <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" targetNamespace="urn:nested-editing">
  <process id="nested.editing" name="Nested editing" isExecutable="true">
  <startEvent id="start" name="Root start"/>
  <subProcess id="outer" name="Outer loop">
  <startEvent id="s1" name="Inner start"/>
  <subProcess id="inner" name="Review scope">
  <startEvent id="s2" name="Review start"/>
  <scriptTask id="task" name="Review task" scriptFormat="qlexpress">
  <script>1</script>
  </scriptTask>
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
  </definitions>
`

function edgeDefinition(model: Model) {
  if (model === 'tbbpm') {
    return `
      <bpm code="edge.editing" name="Edge editing">
      <start id="start" g="20,250,32,32">
      <transition to="first"/>
      </start>
      <scriptTask id="first" name="First task" g="160,240,200,100">
      <action type="script" language="qlexpress">
      <code>1</code>
      </action>
      <transition to="second" name="Review route">
      <?workbench-edge {"waypoints":[{"x":420,"y":150},{"x":540,"y":150}]}?>
      </transition>
      </scriptTask>
      <scriptTask id="second" name="Second task" g="600,240,200,100">
      <action type="script" language="qlexpress">
      <code>2</code>
      </action>
      <transition to="end"/>
      </scriptTask>
      <end id="end" g="900,250,32,32"/>
      </bpm>
    `
  }
  return `
    <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI" xmlns:dc="http://www.omg.org/spec/DD/20100524/DC" xmlns:di="http://www.omg.org/spec/DD/20100524/DI" targetNamespace="urn:edge-editing">
    <process id="edge.editing" name="Edge editing" isExecutable="true">
    <startEvent id="start"/>
    <scriptTask id="first" name="First task" scriptFormat="qlexpress">
    <script>1</script>
    </scriptTask>
    <scriptTask id="second" name="Second task" scriptFormat="qlexpress">
    <script>2</script>
    </scriptTask>
    <endEvent id="end"/>
    <sequenceFlow id="f0" sourceRef="start" targetRef="first"/>
    <sequenceFlow id="review" name="Review route" sourceRef="first" targetRef="second"/>
    <sequenceFlow id="f2" sourceRef="second" targetRef="end"/>
    </process>
    <bpmndi:BPMNDiagram id="diagram">
    <bpmndi:BPMNPlane id="plane" bpmnElement="edge.editing">
    <bpmndi:BPMNShape id="start_di" bpmnElement="start">
    <dc:Bounds x="20" y="250" width="32" height="32"/>
    </bpmndi:BPMNShape>
    <bpmndi:BPMNShape id="first_di" bpmnElement="first">
    <dc:Bounds x="160" y="240" width="200" height="100"/>
    </bpmndi:BPMNShape>
    <bpmndi:BPMNShape id="second_di" bpmnElement="second">
    <dc:Bounds x="600" y="240" width="200" height="100"/>
    </bpmndi:BPMNShape>
    <bpmndi:BPMNShape id="end_di" bpmnElement="end">
    <dc:Bounds x="900" y="250" width="32" height="32"/>
    </bpmndi:BPMNShape>
    <bpmndi:BPMNEdge id="f0_di" bpmnElement="f0">
    <di:waypoint x="52" y="266"/>
    <di:waypoint x="160" y="290"/>
    </bpmndi:BPMNEdge>
    <bpmndi:BPMNEdge id="review_di" bpmnElement="review">
    <di:waypoint x="360" y="290"/>
    <di:waypoint x="420" y="150"/>
    <di:waypoint x="540" y="150"/>
    <di:waypoint x="600" y="290"/>
    </bpmndi:BPMNEdge>
    <bpmndi:BPMNEdge id="f2_di" bpmnElement="f2">
    <di:waypoint x="800" y="290"/>
    <di:waypoint x="900" y="266"/>
    </bpmndi:BPMNEdge>
    </bpmndi:BPMNPlane>
    </bpmndi:BPMNDiagram>
    </definitions>
  `
}

async function openDefinition(page: Page, model: Model, definition: string, name: string) {
  const now = Date.now()
  await page.goto('/build')
  await page.locator('input[type="file"][accept=".json"]').setInputFiles({
    name: 'editing.json',
    mimeType: 'application/json',
    buffer: Buffer.from(
      JSON.stringify({
        formatVersion: 1,
        workbenchVersion: '2.0.0',
        exportedAt: now,
        processes: [
          {
            id: 'editing',
            code: name === 'Nested editing' ? 'nested.editing' : 'edge.editing',
            name,
            type: model.toUpperCase(),
            definition,
            createdAt: now,
            updatedAt: now,
          },
        ],
        snapshots: [],
        templates: [],
      })
    ),
  })
  await page.getByRole('button', { name: '打开 ' + name, exact: true }).click()
  await expect(page.locator('.x6-graph')).toBeVisible()
}

async function selectNode(page: Page, id: string) {
  await page.getByRole('button', { name: '搜索节点（Ctrl+F）', exact: true }).click()
  const dialog = page.getByRole('dialog').filter({ hasText: '搜索节点' })
  const search = dialog.getByRole('searchbox', { name: '搜索节点' })
  await search.fill(id)
  await search.press('Enter')
  await expect(dialog).toBeHidden()
  await expect(page.locator('.studio-node-summary')).toContainText(id)
}

async function nodeParents(page: Page, xml: string) {
  return page.evaluate((source) => {
    const document = new DOMParser().parseFromString(source, 'text/xml')
    const kinds = new Set([
      'start',
      'end',
      'while',
      'subBpm',
      'scriptTask',
      'startEvent',
      'endEvent',
      'subProcess',
    ])
    return Array.from(document.querySelectorAll('[id]'))
      .filter((element) => kinds.has(element.localName))
      .map((element) => ({
        id: element.id || element.getAttribute('id')!,
        name: element.getAttribute('name'),
        parentId: element.parentElement?.getAttribute('id') ?? null,
      }))
  }, xml)
}

async function nodePositions(page: Page, xml: string) {
  return page.evaluate((source) => {
    const document = new DOMParser().parseFromString(source, 'text/xml')
    const result: Record<string, { x: number; y: number }> = {}
    for (const element of document.querySelectorAll('[g]')) {
      if (!element.hasAttribute('id')) continue
      const [x, y] = element.getAttribute('g')!.split(',').map(Number)
      result[element.getAttribute('id')!] = { x, y }
    }
    for (const shape of document.getElementsByTagNameNS('*', 'BPMNShape')) {
      const bounds = shape.getElementsByTagNameNS('*', 'Bounds')[0]
      result[shape.getAttribute('bpmnElement')!] = {
        x: Number(bounds.getAttribute('x')),
        y: Number(bounds.getAttribute('y')),
      }
    }
    return result
  }, xml)
}

async function edgeMovement(page: Page, xml: string) {
  return page.evaluate((source) => {
    const document = new DOMParser().parseFromString(source, 'text/xml')
    const positions: Record<string, { x: number; y: number }> = {}
    for (const node of document.querySelectorAll('[g][id]')) {
      const [x, y] = node.getAttribute('g')!.split(',').map(Number)
      positions[node.getAttribute('id')!] = { x, y }
    }
    for (const shape of document.getElementsByTagNameNS('*', 'BPMNShape')) {
      const bounds = shape.getElementsByTagNameNS('*', 'Bounds')[0]
      positions[shape.getAttribute('bpmnElement')!] = {
        x: Number(bounds.getAttribute('x')),
        y: Number(bounds.getAttribute('y')),
      }
    }
    const bpmnEdge = Array.from(document.getElementsByTagNameNS('*', 'BPMNEdge')).find(
      (edge) => edge.getAttribute('bpmnElement') === 'review'
    )
    if (bpmnEdge) {
      return {
        positions,
        waypoints: Array.from(bpmnEdge.getElementsByTagNameNS('*', 'waypoint'))
          .slice(1, -1)
          .map((point) => ({
            x: Number(point.getAttribute('x')),
            y: Number(point.getAttribute('y')),
          })),
      }
    }
    const transition = Array.from(document.getElementsByTagName('transition')).find(
      (edge) =>
        edge.parentElement?.getAttribute('id') === 'first' && edge.getAttribute('to') === 'second'
    )!
    const geometry = Array.from(transition.childNodes).find(
      (node) => node.nodeType === 7 && node.nodeName === 'workbench-edge'
    ) as ProcessingInstruction
    return {
      positions,
      waypoints: JSON.parse(geometry.data).waypoints as { x: number; y: number }[],
    }
  }, xml)
}

async function dragReviewEdge(page: Page, dx: number, dy: number) {
  const edge = page.locator('.x6-edge').filter({ hasText: 'Review route' })
  await expect(edge).toHaveCount(1)
  const point = await edge.evaluate((element) => {
    const path = element.querySelector('path') as SVGPathElement
    for (const ratio of [0.3, 0.7, 0.2, 0.8]) {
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
  })
  expect(point, 'a visible segment is available for a real pointer drag').not.toBeNull()
  await page.mouse.move(point!.x, point!.y)
  await page.mouse.down()
  await page.mouse.move(point!.x + dx, point!.y + dy, { steps: 12 })
  await page.mouse.up()
}

for (const model of ['tbbpm', 'bpmn'] as const) {
  for (const operation of ['duplicate', 'paste'] as const) {
    test(
      model + ' ' + operation + ' selects only the newly inserted sibling roots',
      async ({ page }) => {
        const errors = trackErrors(page)
        await openDefinition(
          page,
          model,
          model === 'tbbpm' ? nestedTbbpm : nestedBpmn,
          'Nested editing'
        )
        await expect(page.locator('.x6-node')).toHaveCount(9)
        await selectNode(page, 'task')
        await page.keyboard.press('Control+d')
        await expect(page.locator('.x6-node')).toHaveCount(10)

        const before = await exportDesignerXml(page)
        const beforeNodes = await nodeParents(page, before)
        const beforePositions = await nodePositions(page, before)
        const sibling = beforeNodes.find((node) => node.name === 'Review task_副本')!
        expect(sibling).toMatchObject({ parentId: 'inner' })
        const taskCell = page.locator('.x6-node[data-cell-id="task"]')
        const siblingCell = page.locator('.x6-node[data-cell-id="' + sibling.id + '"]')
        await selectNode(page, 'task')
        await expect(taskCell).toHaveClass(/x6-node-selected/)
        await siblingCell.click({ modifiers: ['Control'] })
        await expect(taskCell).toHaveClass(/x6-node-selected/)
        await expect(siblingCell).toHaveClass(/x6-node-selected/)
        await expect(page.locator('.x6-node.x6-node-selected')).toHaveCount(2)

        if (operation === 'duplicate') {
          await page.keyboard.press('Control+d')
        } else {
          await page.keyboard.press('Control+c')
          await page.keyboard.press('Control+v')
        }
        await expect(page.locator('.x6-node')).toHaveCount(12)
        const inserted = await exportDesignerXml(page)
        const afterNodes = await nodeParents(page, inserted)
        const beforeIds = new Set(beforeNodes.map((node) => node.id))
        const roots = afterNodes.filter((node) => !beforeIds.has(node.id))
        expect(roots.map((node) => node.name)).toEqual([
          'Review task_副本',
          'Review task_副本_副本',
        ])
        const parentId =
          operation === 'duplicate'
            ? 'inner'
            : beforeNodes.find((node) => node.id === 'outer')!.parentId
        expect(roots.map((node) => node.parentId)).toEqual([parentId, parentId])
        expect(afterNodes.filter((node) => beforeIds.has(node.id))).toEqual(beforeNodes)
        for (const root of roots) {
          const cell = page.locator('.x6-node[data-cell-id="' + root.id + '"]')
          await expect(cell).toHaveClass(/x6-node-selected/)
        }
        await expect(taskCell).not.toHaveClass(/x6-node-selected/)
        await expect(siblingCell).not.toHaveClass(/x6-node-selected/)
        await expect(page.locator('.x6-node.x6-node-selected')).toHaveCount(2)
        await expect(page.locator('.studio-node-summary')).toContainText(roots[0].id)

        const afterPositions = await nodePositions(page, inserted)
        for (const id of beforeIds) expect(afterPositions[id]).toEqual(beforePositions[id])
        const translation = {
          x: afterPositions[roots[0].id].x - beforePositions.task.x,
          y: afterPositions[roots[0].id].y - beforePositions.task.y,
        }
        expect(Number.isFinite(translation.x) && Number.isFinite(translation.y)).toBe(true)
        expect(translation).not.toEqual({ x: 0, y: 0 })
        expect(afterPositions[roots[1].id]).toEqual({
          x: beforePositions[sibling.id].x + translation.x,
          y: beforePositions[sibling.id].y + translation.y,
        })

        const undo = page.getByRole('button', { name: /^撤销（/ })
        await expect(undo).toBeEnabled()
        await undo.click()
        await expect(page.locator('.x6-node')).toHaveCount(10)
        expect(await exportDesignerXml(page)).toBe(before)
        await assertNoPageErrors(errors)
      }
    )
  }

  test(
    model + ' nested duplicates preserve scope through undo, redo and reload',
    async ({ page }) => {
      const errors = trackErrors(page)
      await openDefinition(
        page,
        model,
        model === 'tbbpm' ? nestedTbbpm : nestedBpmn,
        'Nested editing'
      )
      await expect(page.locator('.x6-node')).toHaveCount(9)
      const original = await exportDesignerXml(page)
      await selectNode(page, 'task')
      await page.keyboard.press('Control+d')
      await expect(page.locator('.x6-node')).toHaveCount(10)
      const duplicated = await exportDesignerXml(page)
      const copiedTask = (await nodeParents(page, duplicated)).find(
        (node) => node.name === 'Review task_副本'
      )
      expect(copiedTask).toMatchObject({ parentId: 'inner' })
      await expect(page.locator('.studio-node-summary')).toContainText(copiedTask!.id)
      await page.getByRole('button', { name: /^撤销（/ }).click()
      await expect(page.locator('.x6-node')).toHaveCount(9)
      expect(await exportDesignerXml(page)).toBe(original)
      await page.getByRole('button', { name: /^重做（/ }).click()
      await expect(page.locator('.x6-node')).toHaveCount(10)
      expect(await exportDesignerXml(page)).toBe(duplicated)

      await selectNode(page, 'inner')
      await page.keyboard.press('Control+d')
      await expect(page.locator('.x6-node')).toHaveCount(15)
      await expect(page.locator('.x6-edge')).toHaveCount(8)
      const withSubtree = await exportDesignerXml(page)
      const hierarchy = await nodeParents(page, withSubtree)
      const copiedScope = hierarchy.find((node) => node.name === 'Review scope_副本')!
      expect(copiedScope).toMatchObject({ parentId: 'outer' })
      expect(hierarchy.filter((node) => node.parentId === copiedScope.id)).toHaveLength(4)
      await page.getByRole('button', { name: /^撤销（/ }).click()
      await expect(page.locator('.x6-node')).toHaveCount(10)
      expect(await exportDesignerXml(page)).toBe(duplicated)
      await page.getByRole('button', { name: /^重做（/ }).click()
      await expect(page.locator('.x6-node')).toHaveCount(15)

      await page.getByRole('button', { name: /^保存/ }).click()
      await expect(page.getByRole('button', { name: '已保存', exact: true })).toBeVisible()
      await page.reload()
      await expect(page.locator('.x6-node')).toHaveCount(15)
      expect(await nodeParents(page, await exportDesignerXml(page))).toEqual(hierarchy)
      await assertNoPageErrors(errors)
    }
  )

  test(
    model + ' explicit scope paste preserves destination ownership through undo and reload',
    async ({ page }) => {
      const errors = trackErrors(page)
      await openDefinition(
        page,
        model,
        model === 'tbbpm' ? nestedTbbpm : nestedBpmn,
        'Nested editing'
      )
      await expect(page.locator('.x6-node')).toHaveCount(9)
      const original = await exportDesignerXml(page)
      await selectNode(page, 'task')
      await page.getByRole('button', { name: '复制（Ctrl+C）', exact: true }).click()
      await selectNode(page, 'outer')
      const nav = page.getByRole('navigation', { name: '流程作用域导航' })
      await expect(nav.getByRole('button', { name: 'Outer loop', exact: true })).toHaveAttribute(
        'aria-current',
        'location'
      )
      await nav.getByRole('button', { name: '粘贴到当前作用域', exact: true }).click()
      await expect(page.locator('.x6-node')).toHaveCount(10)
      await expect(page.locator('.x6-edge')).toHaveCount(6)
      const pasted = await exportDesignerXml(page)
      const hierarchy = await nodeParents(page, pasted)
      const copy = hierarchy.find((node) => node.name === 'Review task_副本')!
      expect(copy).toMatchObject({ parentId: 'outer' })
      expect(hierarchy.find((node) => node.id === 'task')).toMatchObject({ parentId: 'inner' })
      await expect(page.locator('.studio-node-summary')).toContainText(copy.id)
      const copyCell = page.locator('.x6-node[data-cell-id="' + copy.id + '"]')
      await expect(copyCell).toHaveClass(/x6-node-selected/)
      await expect
        .poll(() =>
          copyCell.evaluate((element) => {
            const box = element.getBoundingClientRect()
            const viewport = element.closest('.x6-graph-scroller')?.getBoundingClientRect()
            return (
              !!viewport &&
              box.x + box.width / 2 >= viewport.left &&
              box.x + box.width / 2 <= viewport.right &&
              box.y + box.height / 2 >= viewport.top &&
              box.y + box.height / 2 <= viewport.bottom
            )
          })
        )
        .toBe(true)

      await page.getByRole('button', { name: /^撤销（/ }).click()
      expect(await exportDesignerXml(page)).toBe(original)
      await page.getByRole('button', { name: /^重做（/ }).click()
      expect(await exportDesignerXml(page)).toBe(pasted)
      await page.getByRole('button', { name: /^保存/ }).click()
      await expect(page.getByRole('button', { name: '已保存', exact: true })).toBeVisible()
      await page.reload()
      await expect(page.locator('.x6-node')).toHaveCount(10)
      expect(await nodeParents(page, await exportDesignerXml(page))).toEqual(hierarchy)
      await assertNoPageErrors(errors)
    }
  )

  test(
    model + ' offscreen portable paste appears in the destination viewport',
    async ({ page }) => {
      const errors = trackErrors(page)
      const definition = edgeDefinition(model).replace(
        model === 'tbbpm' ? 'g="160,240,200,100"' : 'x="160" y="240" width="200" height="100"',
        model === 'tbbpm' ? 'g="6000,5000,200,100"' : 'x="6000" y="5000" width="200" height="100"'
      )
      await openDefinition(page, model, definition, 'Edge editing')
      await expect(page.locator('.x6-node')).toHaveCount(4)
      await selectNode(page, 'first')
      await page.getByRole('button', { name: '复制（Ctrl+C）', exact: true }).click()
      await selectNode(page, 'end')
      await page.getByRole('button', { name: '粘贴（Ctrl+V）', exact: true }).click()
      await expect(page.locator('.x6-node')).toHaveCount(5)
      const copy = page.locator('.x6-node').filter({ hasText: 'First task_副本' })
      await expect(copy).toHaveCount(1)
      await expect(copy).toHaveClass(/x6-node-selected/)
      await expect
        .poll(() =>
          copy.evaluate((element) => {
            const box = element.getBoundingClientRect()
            const viewport = element.closest('.x6-graph-scroller')?.getBoundingClientRect()
            return (
              !!viewport &&
              box.x + box.width / 2 >= viewport.left &&
              box.x + box.width / 2 <= viewport.right &&
              box.y + box.height / 2 >= viewport.top &&
              box.y + box.height / 2 <= viewport.bottom
            )
          })
        )
        .toBe(true)
      const pasted = await exportDesignerXml(page)
      await page.getByRole('button', { name: /^保存/ }).click()
      await expect(page.getByRole('button', { name: '已保存', exact: true })).toBeVisible()
      await page.reload()
      await expect(page.locator('.x6-node')).toHaveCount(5)
      expect(await exportDesignerXml(page)).toBe(pasted)
      await assertNoPageErrors(errors)
    }
  )

  test(
    model + ' parent and child layout is atomic and preserves surrounding scopes',
    async ({ page }) => {
      const errors = trackErrors(page)
      await openDefinition(
        page,
        model,
        model === 'tbbpm' ? nestedTbbpm : nestedBpmn,
        'Nested editing'
      )
      await expect(page.locator('.x6-node')).toHaveCount(9)
      await page.getByRole('button', { name: '适应画布', exact: true }).click()
      const original = await exportDesignerXml(page)
      const positions = (xml: string) => nodePositions(page, xml)
      const before = await positions(original)
      const inner = page.locator('.x6-node[data-cell-id="inner"]')
      const task = page.locator('.x6-node[data-cell-id="task"]')
      await selectNode(page, 'inner')
      await expect(inner).toHaveClass(/x6-node-selected/)
      await task.click({ modifiers: ['Control'] })
      await expect(inner).toHaveClass(/x6-node-selected/)
      await expect(task).toHaveClass(/x6-node-selected/)
      await expect(page.locator('.x6-node.x6-node-selected')).toHaveCount(2)
      await page.locator('.x6-canvas-toolbar').getByRole('button').last().click()
      await page.getByRole('menuitem', { name: '左对齐', exact: true }).click()
      const aligned = await exportDesignerXml(page)
      expect(await exportDesignerXml(page)).toBe(aligned)
      await expect(
        page.locator('.ant-message-notice').filter({ hasText: 'XML 已导出' })
      ).toHaveCount(1)
      const targetX = Math.min(before.inner.x, before.task.x)
      const parentOffset = targetX - before.inner.x
      const expected = structuredClone(before)
      for (const id of ['inner', 's2', 'e2']) expected[id].x += parentOffset
      expected.task.x = targetX
      expect(await positions(aligned)).toEqual(expected)
      expect(await nodeParents(page, aligned)).toEqual(await nodeParents(page, original))
      expect(aligned).not.toBe(original)

      await page.getByRole('button', { name: /^撤销（/ }).click()
      expect(await exportDesignerXml(page)).toBe(original)
      await page.getByRole('button', { name: /^重做（/ }).click()
      expect(await exportDesignerXml(page)).toBe(aligned)
      await page.getByRole('button', { name: /^保存/ }).click()
      await expect(page.getByRole('button', { name: '已保存', exact: true })).toBeVisible()
      await page.reload()
      await expect(page.locator('.x6-node')).toHaveCount(9)
      expect(await positions(await exportDesignerXml(page))).toEqual(expected)
      await assertNoPageErrors(errors)
    }
  )

  test(
    model + ' mixed node and independent edge movement stays atomic through reload',
    async ({ page }) => {
      const errors = trackErrors(page)
      await openDefinition(page, model, edgeDefinition(model), 'Edge editing')
      await expect(page.locator('.x6-node')).toHaveCount(4)
      await page.getByRole('button', { name: '适应画布', exact: true }).click()
      await dragReviewEdge(page, 0, 0)
      const edge = page.locator('.x6-edge').filter({ hasText: 'Review route' })
      await expect(edge).toHaveClass(/x6-edge-selected/)
      const node = page.locator('.x6-node[data-cell-id="start"]')
      await node.click({ modifiers: ['Control'] })
      await expect(node).toHaveClass(/x6-node-selected/)
      await expect(edge).toHaveClass(/x6-edge-selected/)
      await expect(page.locator('.x6-node.x6-node-selected')).toHaveCount(1)
      await expect(page.locator('.x6-edge.x6-edge-selected')).toHaveCount(1)

      const original = await exportDesignerXml(page)
      const before = await edgeMovement(page, original)
      const box = await node.boundingBox()
      expect(box).not.toBeNull()
      const origin = { x: box!.x + box!.width / 2, y: box!.y + box!.height / 2 }
      await page.mouse.move(origin.x, origin.y)
      await page.mouse.down()
      await page.mouse.move(origin.x + 70, origin.y + 50, { steps: 12 })
      await page.mouse.up()

      const moved = await exportDesignerXml(page)
      const after = await edgeMovement(page, moved)
      const delta = {
        x: after.positions.start.x - before.positions.start.x,
        y: after.positions.start.y - before.positions.start.y,
      }
      expect(delta).not.toEqual({ x: 0, y: 0 })
      for (const id of ['first', 'second', 'end'])
        expect(after.positions[id]).toEqual(before.positions[id])
      expect(after.waypoints).toEqual(
        before.waypoints.map(({ x, y }) => ({ x: x + delta.x, y: y + delta.y }))
      )
      await page.getByRole('button', { name: /^撤销（/ }).click()
      expect(await exportDesignerXml(page)).toBe(original)
      await page.getByRole('button', { name: /^重做（/ }).click()
      expect(await exportDesignerXml(page)).toBe(moved)
      await page.getByRole('button', { name: /^保存/ }).click()
      await expect(page.getByRole('button', { name: '已保存', exact: true })).toBeVisible()
      await page.reload()
      await expect(page.locator('.x6-node')).toHaveCount(4)
      expect(await exportDesignerXml(page)).toBe(moved)
      await assertNoPageErrors(errors)
    }
  )

  test(
    model + ' each bent edge drag is one undoable change and survives reload',
    async ({ page }) => {
      const errors = trackErrors(page)
      await openDefinition(page, model, edgeDefinition(model), 'Edge editing')
      await expect(page.locator('.x6-node')).toHaveCount(4)
      await expect(page.locator('.x6-edge')).toHaveCount(3)
      await page.getByRole('button', { name: '适应画布', exact: true }).click()
      const original = await exportDesignerXml(page)
      await dragReviewEdge(page, 45, -35)
      const firstMove = await exportDesignerXml(page)
      expect(firstMove).not.toBe(original)
      await page.getByRole('button', { name: /^撤销（/ }).click()
      expect(await exportDesignerXml(page)).toBe(original)
      await page.getByRole('button', { name: /^重做（/ }).click()
      expect(await exportDesignerXml(page)).toBe(firstMove)

      await dragReviewEdge(page, -30, 25)
      const secondMove = await exportDesignerXml(page)
      expect(secondMove).not.toBe(firstMove)
      await page.getByRole('button', { name: /^撤销（/ }).click()
      expect(await exportDesignerXml(page)).toBe(firstMove)
      await page.getByRole('button', { name: /^重做（/ }).click()
      expect(await exportDesignerXml(page)).toBe(secondMove)

      await page.getByRole('button', { name: /^保存/ }).click()
      await expect(page.getByRole('button', { name: '已保存', exact: true })).toBeVisible()
      await page.reload()
      await expect(page.locator('.x6-edge')).toHaveCount(3)
      expect(await exportDesignerXml(page)).toBe(secondMove)
      await assertNoPageErrors(errors)
    }
  )
}
