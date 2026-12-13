import { expect, type Page, test } from '@playwright/test'

import { assertNoPageErrors, exportDesignerXml, trackErrors } from './journey-helpers'

type Model = 'tbbpm' | 'bpmn'

function largeFlow(model: Model) {
  const tasks = Array.from({ length: 200 }, (_, index) => ({
    id: 'task_' + String(index + 1).padStart(3, '0'),
    name: 'Order step ' + String(index + 1).padStart(3, '0'),
    x: 140 + (index % 20) * 260,
    y: 90 + Math.floor(index / 20) * 170,
    width: 160,
    height: 80,
    kind: 'scriptTask',
  }))
  const nodes = [
    { id: 'start', name: '', x: 20, y: 114, width: 32, height: 32, kind: 'start' },
    ...tasks,
    { id: 'end', name: '', x: 5330, y: 1644, width: 32, height: 32, kind: 'end' },
  ]
  if (model === 'tbbpm')
    return (
      '<bpm code="large.flow" name="Large flow acceptance">' +
      nodes
        .map(
          (node, index) =>
            '<' +
            node.kind +
            ' id="' +
            node.id +
            '" name="' +
            node.name +
            '" g="' +
            [node.x, node.y, node.width, node.height].join(',') +
            '">' +
            (node.kind === 'scriptTask'
              ? '<action type="script" language="qlexpress"><code>1</code></action>'
              : '') +
            (nodes[index + 1] ? '<transition to="' + nodes[index + 1].id + '"/>' : '') +
            '</' +
            node.kind +
            '>'
        )
        .join('') +
      '</bpm>'
    )

  const edges = nodes.slice(0, -1).map((source, index) => ({
    id: 'f' + index,
    source,
    target: nodes[index + 1],
  }))
  return (
    '<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI" xmlns:dc="http://www.omg.org/spec/DD/20100524/DC" xmlns:di="http://www.omg.org/spec/DD/20100524/DI" targetNamespace="urn:large-flow">' +
    '<process id="large.flow" name="Large flow acceptance" isExecutable="true">' +
    '<startEvent id="start"/>' +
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
    '<endEvent id="end"/>' +
    edges
      .map(
        (edge) =>
          '<sequenceFlow id="' +
          edge.id +
          '" sourceRef="' +
          edge.source.id +
          '" targetRef="' +
          edge.target.id +
          '"/>'
      )
      .join('') +
    '</process><bpmndi:BPMNDiagram id="diagram"><bpmndi:BPMNPlane id="plane" bpmnElement="large.flow">' +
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
    edges
      .map(
        ({ id, source, target }) =>
          '<bpmndi:BPMNEdge id="' +
          id +
          '_di" bpmnElement="' +
          id +
          '"><di:waypoint x="' +
          (source.x + source.width) +
          '" y="' +
          (source.y + source.height / 2) +
          '"/><di:waypoint x="' +
          target.x +
          '" y="' +
          (target.y + target.height / 2) +
          '"/></bpmndi:BPMNEdge>'
      )
      .join('') +
    '</bpmndi:BPMNPlane></bpmndi:BPMNDiagram></definitions>'
  )
}

async function stableCamera(page: Page) {
  return page.locator('.x6-graph-scroller').evaluate(async (element) => {
    const deadline = performance.now() + 5000
    let previous: number[] | undefined
    let stableFrames = 0
    while (performance.now() < deadline) {
      await new Promise<void>((resolve) => requestAnimationFrame(() => resolve()))
      const bounds = element.getBoundingClientRect()
      const matrix = element.querySelector<SVGGElement>('.x6-graph-svg-viewport')?.getScreenCTM()
      if (!matrix || element.clientWidth <= 1 || element.clientHeight <= 1) continue
      const center = new DOMPoint(
        bounds.left + element.clientLeft + element.clientWidth / 2,
        bounds.top + element.clientTop + element.clientHeight / 2
      ).matrixTransform(matrix.inverse())
      const current = [
        center.x,
        center.y,
        Math.hypot(matrix.a, matrix.b),
        element.clientWidth,
        element.clientHeight,
      ]
      stableFrames =
        previous && current.every((value, index) => Math.abs(value - previous![index]) < 1e-7)
          ? stableFrames + 1
          : 0
      previous = current
      if (stableFrames >= 8)
        return {
          centerX: current[0],
          centerY: current[1],
          scale: current[2],
          width: current[3],
          height: current[4],
        }
    }
    throw new Error('The large flow camera did not settle')
  })
}

type Camera = Awaited<ReturnType<typeof stableCamera>>

async function contentBounds(page: Page) {
  return page.locator('.x6-graph-scroller').evaluate((element) => {
    const box = element.getBoundingClientRect()
    const viewport = {
      left: box.left + element.clientLeft,
      top: box.top + element.clientTop,
      right: box.left + element.clientLeft + element.clientWidth,
      bottom: box.top + element.clientTop + element.clientHeight,
    }
    const nodes = Array.from(element.querySelectorAll('.x6-node')).map((node) => {
      const rect = node.getBoundingClientRect()
      return {
        id: node.getAttribute('data-cell-id'),
        left: rect.left,
        top: rect.top,
        right: rect.right,
        bottom: rect.bottom,
      }
    })
    return {
      viewportWidth: innerWidth,
      viewport,
      nodeCount: nodes.length,
      bounds: {
        left: Math.min(...nodes.map((node) => node.left)),
        top: Math.min(...nodes.map((node) => node.top)),
        right: Math.max(...nodes.map((node) => node.right)),
        bottom: Math.max(...nodes.map((node) => node.bottom)),
      },
      outside: nodes
        .filter(
          (node) =>
            node.left < viewport.left - 1 ||
            node.top < viewport.top - 1 ||
            node.right > viewport.right + 1 ||
            node.bottom > viewport.bottom + 1
        )
        .map((node) => node.id),
    }
  })
}

function expectSameCamera(actual: Camera, expected: Camera) {
  expect(actual.scale).toBeCloseTo(expected.scale, 7)
  expect(Math.abs(actual.centerX - expected.centerX) * expected.scale).toBeLessThanOrEqual(1 + 1e-6)
  expect(Math.abs(actual.centerY - expected.centerY) * expected.scale).toBeLessThanOrEqual(1 + 1e-6)
}

async function saveDocument(page: Page) {
  const save = page.locator('.header-save-btn')
  if (await save.isEnabled()) await save.click()
  await expect(save).toHaveText(/^(已保存|Saved)$/)
}

async function modelSnapshot(page: Page, model: Model) {
  const source = await exportDesignerXml(page)
  return page.evaluate(
    ({ source, model }) => {
      const xml = new DOMParser().parseFromString(source, 'application/xml')
      if (xml.querySelector('parsererror')) throw new Error('Exported XML could not be parsed')
      const geometry: Record<string, number[]> = {}
      if (model === 'tbbpm') {
        for (const node of xml.querySelectorAll('[g][id]'))
          geometry[node.getAttribute('id')!] = node.getAttribute('g')!.split(',').map(Number)
      } else {
        for (const node of xml.getElementsByTagNameNS('*', 'BPMNShape')) {
          const bounds = node.getElementsByTagNameNS('*', 'Bounds')[0]
          geometry[node.getAttribute('bpmnElement')!] = ['x', 'y', 'width', 'height'].map((key) =>
            Number(bounds.getAttribute(key))
          )
        }
      }
      const names = Object.fromEntries(
        Object.keys(geometry).map((id) => [
          id,
          xml.querySelector('[id="' + id + '"]')?.getAttribute('name') ?? '',
        ])
      )
      const scripts = Object.fromEntries(
        Array.from(xml.getElementsByTagNameNS('*', 'scriptTask')).map((node) => [
          node.getAttribute('id'),
          {
            language:
              node.getAttribute('scriptFormat') ??
              node.querySelector('action')?.getAttribute('language'),
            code:
              node.getElementsByTagNameNS('*', 'script')[0]?.textContent?.trim() ??
              node.querySelector('code')?.textContent?.trim(),
          },
        ])
      )
      const endpoints =
        model === 'tbbpm'
          ? Array.from(xml.querySelectorAll('transition')).map(
              (edge) => edge.parentElement?.getAttribute('id') + '>' + edge.getAttribute('to')
            )
          : Array.from(xml.getElementsByTagNameNS('*', 'sequenceFlow')).map(
              (edge) => edge.getAttribute('sourceRef') + '>' + edge.getAttribute('targetRef')
            )
      return { geometry, names, scripts, endpoints: endpoints.sort() }
    },
    { source, model }
  )
}

async function searchNode(page: Page, id: string) {
  const trigger = page.getByRole('button', { name: /^(搜索节点|Search nodes).*Ctrl\+F/ })
  await trigger.focus()
  await expect(trigger).toBeFocused()
  await trigger.press('Enter')
  const dialog = page.getByRole('dialog').filter({ hasText: /搜索节点|Search nodes/ })
  const input = dialog.getByRole('searchbox', { name: /^(搜索节点|Search nodes)$/ })
  await input.fill(id)
  await input.press('Enter')
  await expect(dialog).toBeHidden()
  await expect(page.locator('.x6-node-selected')).toHaveAttribute('data-cell-id', id)
  await expect(trigger).toBeFocused()
}

async function outlineSelection(page: Page) {
  return page.locator('.studio-outline').evaluate((element) => {
    const selected = element.querySelector<HTMLElement>('.studio-outline-row[aria-pressed="true"]')
    const outer = element.getBoundingClientRect()
    const bounds = selected?.getBoundingClientRect()
    return {
      name: selected?.querySelector('strong')?.textContent,
      range: element.querySelector('.designer-result-pager > span')?.textContent,
      scrollTop: element.scrollTop,
      containsFocus: element.contains(document.activeElement),
      visible: Boolean(
        bounds &&
        bounds.top >= outer.top + element.clientTop - 1 &&
        bounds.bottom <= outer.top + element.clientTop + element.clientHeight + 1
      ),
    }
  })
}

for (const [model, language, theme] of [
  ['tbbpm', 'zh', 'light'],
  ['bpmn', 'en', 'dark'],
] as const) {
  test(
    model + ': large flows remain navigable across zoom, documents and outline pages',
    async ({ page }) => {
      test.setTimeout(120_000)
      const errors = trackErrors(page)
      const writes: string[] = []
      const timings: Record<string, number> = {}
      const measurements: unknown[] = []
      const cameras: Record<string, Camera> = {}
      const outline: unknown[] = []
      page.on('request', (request) => {
        const pathname = new URL(request.url()).pathname
        if (pathname.startsWith('/api/') && !['GET', 'HEAD', 'OPTIONS'].includes(request.method()))
          writes.push(request.method() + ' ' + pathname)
      })
      try {
        await page.addInitScript(
          ({ language, theme }) => {
            localStorage.setItem('compileflow:language', language)
            localStorage.setItem('compileflow:theme', theme)
          },
          { language, theme }
        )
        await page.setViewportSize({ width: 1440, height: 1000 })
        await page.goto('/build/designer?source=new&modelType=' + model)
        await expect(page).toHaveURL(/processId=/)
        await expect(page.locator('.x6-graph-scroller')).toBeVisible()
        await page.locator('.header-more-btn').click()
        const [chooser] = await Promise.all([
          page.waitForEvent('filechooser'),
          page
            .getByRole('menuitem')
            .filter({ hasText: /导入 XML|Import XML/ })
            .click(),
        ])
        const importStarted = await page.evaluate(() => performance.now())
        await chooser.setFiles({
          name: 'large-flow.' + (model === 'tbbpm' ? 'bpm' : 'bpmn'),
          mimeType: 'application/xml',
          buffer: Buffer.from(largeFlow(model)),
        })
        await expect(page.locator('.x6-node')).toHaveCount(202)
        await expect(page.locator('.x6-edge')).toHaveCount(201)
        timings.importToVisibleNodesMs =
          (await page.evaluate(() => performance.now())) - importStarted
        await expect(page.locator('.flow-name-text')).toHaveText('Large flow acceptance')
        await saveDocument(page)
        const before = await modelSnapshot(page, model)
        expect(Object.keys(before.geometry)).toHaveLength(202)
        expect(Object.keys(before.scripts)).toHaveLength(200)
        expect(before.endpoints).toHaveLength(201)

        for (const width of [1440, 390]) {
          await page.setViewportSize({ width, height: 1000 })
          await stableCamera(page)
          await page.getByRole('button', { name: /^(适应画布|Fit to canvas)$/ }).click()
          const camera = await stableCamera(page)
          await expect.poll(async () => (await contentBounds(page)).outside).toEqual([])
          const bounds = await contentBounds(page)
          expect(bounds.nodeCount).toBe(202)
          expect(bounds.viewport.left).toBeGreaterThanOrEqual(-1)
          expect(bounds.viewport.right).toBeLessThanOrEqual(width + 1)
          expect(camera.scale).toBeGreaterThanOrEqual(0.01)
          expect(camera.scale).toBeLessThanOrEqual(1)
          measurements.push({ camera, ...bounds })
          cameras['fit-' + width] = camera
          await test.info().attach('large-flow-fit-' + width, {
            body: await page.screenshot(),
            contentType: 'image/png',
          })
        }

        const lowCamera = cameras['fit-390']
        expect(lowCamera.scale).toBeLessThan(0.1)
        const timeOrigin = await page.evaluate(() => performance.timeOrigin)
        await page.locator('.document-library-link').click()
        await page.getByRole('button', { name: /^(使用 TBBPM 入门模板|Use TBBPM Starter)/ }).click()
        await expect(page.locator('.x6-node')).toHaveCount(2)
        await page
          .locator('.document-session-open')
          .filter({ hasText: 'Large flow acceptance' })
          .click()
        await expect(page.locator('.x6-node')).toHaveCount(202)
        expect(await page.evaluate(() => performance.timeOrigin)).toBe(timeOrigin)
        cameras.restored = await stableCamera(page)
        expectSameCamera(cameras.restored, lowCamera)

        const viewport = await page.locator('.x6-graph-scroller').boundingBox()
        expect(viewport).not.toBeNull()
        await page.mouse.move(viewport!.x + viewport!.width / 2, viewport!.y + viewport!.height / 2)
        await page.keyboard.down('Control')
        try {
          await page.mouse.wheel(0, -100)
          await expect
            .poll(async () => (await stableCamera(page)).scale)
            .toBeGreaterThan(lowCamera.scale)
          cameras.afterWheel = await stableCamera(page)
        } finally {
          await page.keyboard.up('Control')
        }
        expect(cameras.afterWheel.scale).toBeLessThan(0.1)

        await page.setViewportSize({ width: 1440, height: 1000 })
        await stableCamera(page)
        if ((await page.locator('#studio-dock-left').getAttribute('aria-hidden')) === 'true')
          await page.locator('.sider-float-trigger--left').click()
        await page.getByRole('button', { name: /^(大纲|Outline)$/ }).click()
        const searchStarted = await page.evaluate(() => performance.now())
        await searchNode(page, 'task_200')
        cameras.located = await stableCamera(page)
        expect(cameras.located.scale).toBeGreaterThanOrEqual(0.8)
        await expect.poll(async () => (await outlineSelection(page)).visible).toBe(true)
        const last = await outlineSelection(page)
        expect(last.name).toBe('Order step 200')
        expect(last.range).toMatch(/201–202.*202/)
        expect(last.containsFocus).toBe(false)
        outline.push(last)
        timings.findLastNodeMs = (await page.evaluate(() => performance.now())) - searchStarted

        await searchNode(page, 'task_001')
        await expect.poll(async () => (await outlineSelection(page)).visible).toBe(true)
        await searchNode(page, 'task_090')
        await expect.poll(async () => (await outlineSelection(page)).visible).toBe(true)
        const samePage = await outlineSelection(page)
        expect(samePage.name).toBe('Order step 090')
        expect(samePage.range).toMatch(/1–100.*202/)
        expect(samePage.scrollTop).toBeGreaterThan(0)
        expect(samePage.containsFocus).toBe(false)
        outline.push(samePage)

        await searchNode(page, 'task_200')
        const newName = 'Reviewed final order step'
        await page.getByRole('textbox', { name: /^(节点名称|Node name)$/ }).fill(newName)
        await page.getByRole('textbox', { name: /^(节点名称|Node name)$/ }).press('Tab')
        await expect(page.locator('.studio-outline-row[aria-pressed="true"] strong')).toHaveText(
          newName
        )
        const saveStarted = Date.now()
        await saveDocument(page)
        await page.reload()
        await expect(page.locator('.x6-node')).toHaveCount(202)
        await expect(page.locator('.x6-edge')).toHaveCount(201)
        const restored = await modelSnapshot(page, model)
        expect(restored).toEqual({ ...before, names: { ...before.names, task_200: newName } })
        timings.saveAndReloadMs = Date.now() - saveStarted
      } finally {
        await test.info().attach('large-flow-evidence', {
          body: JSON.stringify({
            model,
            language,
            theme,
            timings,
            timingScope:
              'Single browser observations including test coordination; not a benchmark.',
            measurements,
            cameras,
            outline,
            rawErrors: errors.map((error) => error.message),
            writes,
          }),
          contentType: 'application/json',
        })
      }
      expect(writes).toEqual([])
      await assertNoPageErrors(errors)
    }
  )
}
