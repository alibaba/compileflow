import { expect, type Locator, type Page, test } from '@playwright/test'

import { exportDesignerXml } from './journey-helpers'

type Model = 'tbbpm' | 'bpmn'
type Language = 'zh' | 'en'

function definition(model: Model) {
  const nodes = [
    { id: 'start', x: 20, y: 200, width: 32, height: 32 },
    { id: 'a', x: 180, y: 170, width: 200, height: 100 },
    { id: 'b', x: 550, y: 170, width: 200, height: 100 },
    { id: 'end', x: 900, y: 200, width: 32, height: 32 },
  ]
  if (model === 'tbbpm')
    return (
      '<bpm code="context.menu" name="Context menu">' +
      '<start id="start" g="20,200,32,32"><transition to="a"/></start>' +
      nodes
        .slice(1, 3)
        .map(
          (node, index) =>
            '<scriptTask id="' +
            node.id +
            '" name="Task ' +
            (index ? 'B' : 'A') +
            '" g="' +
            [node.x, node.y, node.width, node.height].join(',') +
            '"><action type="script" language="qlexpress"><code>1</code></action><transition to="' +
            (index ? 'end' : 'b') +
            '"/></scriptTask>'
        )
        .join('') +
      '<end id="end" g="900,200,32,32"/></bpm>'
    )
  return (
    '<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI" xmlns:dc="http://www.omg.org/spec/DD/20100524/DC" xmlns:di="http://www.omg.org/spec/DD/20100524/DI" targetNamespace="urn:context-menu">' +
    '<process id="context.menu" name="Context menu" isExecutable="true"><startEvent id="start"/>' +
    '<scriptTask id="a" name="Task A" scriptFormat="qlexpress"><script>1</script></scriptTask>' +
    '<scriptTask id="b" name="Task B" scriptFormat="qlexpress"><script>1</script></scriptTask><endEvent id="end"/>' +
    '<sequenceFlow id="f0" sourceRef="start" targetRef="a"/><sequenceFlow id="route" sourceRef="a" targetRef="b"/><sequenceFlow id="f2" sourceRef="b" targetRef="end"/></process>' +
    '<bpmndi:BPMNDiagram id="diagram"><bpmndi:BPMNPlane id="plane" bpmnElement="context.menu">' +
    nodes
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
    [
      ['f0', 52, 216, 180, 220],
      ['route', 380, 220, 550, 220],
      ['f2', 750, 220, 900, 216],
    ]
      .map(
        ([id, x1, y1, x2, y2]) =>
          '<bpmndi:BPMNEdge id="' +
          id +
          '_di" bpmnElement="' +
          id +
          '"><di:waypoint x="' +
          x1 +
          '" y="' +
          y1 +
          '"/><di:waypoint x="' +
          x2 +
          '" y="' +
          y2 +
          '"/></bpmndi:BPMNEdge>'
      )
      .join('') +
    '</bpmndi:BPMNPlane></bpmndi:BPMNDiagram></definitions>'
  )
}

async function openDefinition(page: Page, model: Model, language: Language, width = 1560) {
  await page.addInitScript(
    ({ language }) => {
      localStorage.setItem('compileflow:language', language)
      localStorage.setItem('compileflow:theme', language === 'zh' ? 'light' : 'dark')
    },
    { language }
  )
  await page.setViewportSize({ width, height: 980 })
  await page.goto('/build/designer?source=new&modelType=' + model)
  await expect(page).toHaveURL(/processId=/)
  await expect(page.locator('.x6-graph')).toBeVisible()
  const trigger = page.locator('.header-more-btn')
  const compact = (await trigger.getAttribute('aria-haspopup')) === 'dialog'
  const [chooser] = await Promise.all([
    page.waitForEvent('filechooser'),
    (async () => {
      await trigger.click()
      const label = /^(导入 XML|Import XML)$/
      if (compact) {
        const dialog = page
          .getByRole('dialog')
          .filter({ has: page.getByRole('button', { name: label }) })
        await expect(dialog).toBeVisible()
        await expect(dialog).not.toHaveClass(/ant-zoom-appear/)
        await dialog.getByRole('button', { name: label }).click()
      } else {
        await page.getByText(label).click()
      }
    })(),
  ])
  await chooser.setFiles({
    name: 'context.' + (model === 'tbbpm' ? 'bpm' : 'bpmn'),
    mimeType: 'application/xml',
    buffer: Buffer.from(definition(model)),
  })
  await expect(page.locator('.x6-node')).toHaveCount(4)
  await expect(page.locator('.x6-edge')).toHaveCount(3)
  await expect(page.locator('.ant-dropdown:visible')).toHaveCount(0)
  await page.getByRole('button', { name: /^(适应画布|Fit to canvas)$/ }).click()
}

function route(page: Page, model: Model) {
  return page.locator(
    '.x6-edge[data-cell-id="' + (model === 'tbbpm' ? 'transition_1' : 'route') + '"]'
  )
}

async function openContextMenu(page: Page, edge: Locator, nearEnd = false) {
  const point = await edge.evaluate(
    (element, ratios) => {
      const path = element.querySelector('path') as SVGPathElement
      for (const ratio of ratios) {
        const point = path
          .getPointAtLength(path.getTotalLength() * ratio)
          .matrixTransform(path.getScreenCTM()!)
        const hit = document.elementFromPoint(point.x, point.y)
        if (hit && element.contains(hit)) return { x: point.x, y: point.y }
      }
      return null
    },
    nearEnd ? [0.9, 0.85, 0.8, 0.95, 0.7] : [0.5, 0.3, 0.7, 0.2, 0.8]
  )
  expect(point, 'the visible connection has a real pointer target').not.toBeNull()
  await page.mouse.click(point!.x, point!.y, { button: 'right' })
  const menu = page
    .getByRole('menu')
    .filter({ hasText: /删除连线|Delete connection/ })
    .first()
  await expect(menu).toBeVisible()
  await expect
    .poll(() => menu.evaluate((element) => element.contains(document.activeElement)))
    .toBe(true)
  return menu
}

async function selectA(page: Page) {
  await page.locator('.x6-node[data-cell-id="a"]').click()
  await expect(page.locator('.x6-node-selected')).toHaveCount(1)
  await expect(page.locator('.x6-node[data-cell-id="a"]')).toHaveClass(/x6-node-selected/)
}

async function activeElement(page: Page) {
  return page.evaluate(() => ({
    tag: document.activeElement?.tagName,
    id: document.activeElement?.id,
    role: document.activeElement?.getAttribute('role'),
  }))
}

for (const [model, language] of [
  ['tbbpm', 'zh'],
  ['bpmn', 'en'],
] as const) {
  test(
    model + ': context menu owns the keyboard and leaves the previous selection intact',
    async ({ page }) => {
      const errors: string[] = []
      page.on('pageerror', (error) => errors.push(error.message))
      try {
        await openDefinition(page, model, language)
        const original = await exportDesignerXml(page)
        await selectA(page)
        const before = await activeElement(page)
        let menu = await openContextMenu(page, route(page, model))
        await page.keyboard.press('Delete')
        await page.keyboard.press('ControlOrMeta+z')
        await expect(page.locator('.x6-node')).toHaveCount(4)
        await expect(page.locator('.x6-edge')).toHaveCount(3)
        await expect(page.locator('.x6-node[data-cell-id="a"]')).toHaveClass(/x6-node-selected/)
        await page.keyboard.press('Escape')
        await expect(menu).toBeHidden()
        await expect.poll(() => activeElement(page)).toEqual(before)
        expect(await exportDesignerXml(page)).toBe(original)

        await selectA(page)
        menu = await openContextMenu(page, route(page, model))
        await page.keyboard.press('ArrowDown')
        await expect(
          menu.getByRole('menuitem').filter({ hasText: /连接线属性|Connection properties/ })
        ).toBeFocused()
        await page.keyboard.press('ArrowDown')
        await expect(
          menu.getByRole('menuitem').filter({ hasText: /删除连线|Delete connection/ })
        ).toBeFocused()
        await page.keyboard.press('Enter')
        await expect(menu).toBeHidden()
        await expect(page.locator('.x6-node')).toHaveCount(4)
        await expect(page.locator('.x6-edge')).toHaveCount(2)
        await expect(route(page, model)).toHaveCount(0)
        await page.getByRole('button', { name: /^(撤销|Undo)/ }).click()
        await expect(page.locator('.x6-edge')).toHaveCount(3)
        expect(await exportDesignerXml(page)).toBe(original)

        await selectA(page)
        menu = await openContextMenu(page, route(page, model))
        await page.keyboard.press('Tab')
        await expect(menu).toBeHidden()
        expect(
          await page.evaluate(() => document.activeElement?.closest('[role="menu"]') !== null)
        ).toBe(false)

        await selectA(page)
        menu = await openContextMenu(page, route(page, model))
        const input = page.getByRole('textbox', { name: /^(节点名称|Node name)$/ })
        await input.click()
        await expect(menu).toBeHidden()
        await expect(input).toBeFocused()
        expect(await exportDesignerXml(page)).toBe(original)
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
    model + ': expanding the insertion submenu stays inside a narrow viewport',
    async ({ page }) => {
      const errors: string[] = []
      page.on('pageerror', (error) => errors.push(error.message))
      try {
        await openDefinition(page, model, language, 390)
        const graph = await page.locator('.x6-graph-scroller').boundingBox()
        const node = await page.locator('.x6-node[data-cell-id="b"]').boundingBox()
        expect(graph).not.toBeNull()
        expect(node).not.toBeNull()
        await page.mouse.move(node!.x + node!.width / 2, node!.y + node!.height / 2)
        await page.mouse.down()
        await page.mouse.move(node!.x + node!.width / 2, graph!.y + graph!.height - 64, {
          steps: 12,
        })
        await page.mouse.up()
        await selectA(page)
        const menu = await openContextMenu(page, route(page, model), true)
        const before = await menu.boundingBox()
        const properties = menu
          .getByRole('menuitem')
          .filter({ hasText: /连接线属性|Connection properties/ })
        await properties.hover()
        await expect(properties).toBeFocused()
        await expect(properties).toHaveClass(/ant-menu-item-active/)
        await page.keyboard.press('Home')
        await expect(
          menu
            .getByRole('menuitem')
            .filter({ hasText: /在连线上插入节点|Insert node on connection/ })
        ).toBeFocused()
        await page.keyboard.press('Enter')
        await expect(menu.locator('.ant-menu-submenu-open')).toBeVisible()
        await expect(
          page.locator('.ant-motion-collapse-appear,.ant-motion-collapse-enter')
        ).toHaveCount(0)
        await expect
          .poll(() =>
            menu.evaluate((element) => {
              const box = element.getBoundingClientRect()
              return (
                box.bottom <= window.innerHeight - 7 &&
                box.top >= 7 &&
                box.left >= 7 &&
                box.right <= window.innerWidth - 7
              )
            })
          )
          .toBe(true)
        const after = await menu.boundingBox()
        await page.keyboard.press('End')
        const remove = menu.getByRole('menuitem').filter({ hasText: /删除连线|Delete connection/ })
        await expect(remove).toBeFocused()
        await expect(remove).toBeInViewport({ ratio: 1 })
        await test.info().attach('context-menu-layout', {
          body: JSON.stringify({ width: 390, before, after }),
          contentType: 'application/json',
        })
        await test.info().attach('context-menu-narrow', {
          body: await page.screenshot({ fullPage: true }),
          contentType: 'image/png',
        })
        await page.keyboard.press('Escape')
        await expect(menu).toBeHidden()
        await expect(page.locator('.x6-node')).toHaveCount(4)
        await expect(page.locator('.x6-edge')).toHaveCount(3)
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
