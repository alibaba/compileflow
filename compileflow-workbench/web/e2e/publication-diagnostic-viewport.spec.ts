import { expect, test, type Page } from '@playwright/test'

// A 100-node in-memory fixture verifies that diagnostic navigation leaves the
// target readable inside the visible canvas. Geometry comes from the rendered
// DOM in a connected/mock Vite build; every /api/ request is intercepted.
type Model = 'BPMN' | 'TBBPM'
type Rect = { x: number; y: number; width: number; height: number }
type Frame = {
  frame: number
  viewport: Rect
  node: Rect
  insideViewport: boolean
  zoom: number
}

const taskCount = 98
const targetId = 'Task_98'

function largeFixture(model: Model, code: string): string {
  const ids = ['Start', ...Array.from({ length: taskCount }, (_, i) => `Task_${i + 1}`), 'End']
  if (model === 'TBBPM') {
    const tasks = ids.slice(1, -1).map(
      (id, i) => `
      <scriptTask id="${id}" name="Readable diagnostic ${id}" g="${290 + i * 240},150,160,80">
        <action type="script" language="qlexpress"><code><![CDATA[1]]></code></action>
        <transition to="${ids[i + 2]}"/>
      </scriptTask>`
    )
    return `<bpm code="${code}" name="${code}">
      <start id="Start" name="Start" g="50,170,40,40"><transition to="Task_1"/></start>
      ${tasks.join('\n')}
      <end id="End" name="End" g="${50 + 99 * 240},170,40,40"/>
    </bpm>`
  }
  const tasks = ids.slice(1, -1).map(
    (id) => `
    <bpmn:scriptTask id="${id}" name="Readable diagnostic ${id}" scriptFormat="qlexpress">
      <bpmn:script><![CDATA[1]]></bpmn:script>
    </bpmn:scriptTask>`
  )
  const flows = ids
    .slice(0, -1)
    .map(
      (id, i) => `<bpmn:sequenceFlow id="Flow_${i}" sourceRef="${id}" targetRef="${ids[i + 1]}"/>`
    )
  const shapes = ids.map((id, i) => {
    const event = i === 0 || i === ids.length - 1
    return `<bpmndi:BPMNShape id="Shape_${id}" bpmnElement="${id}">
      <dc:Bounds x="${50 + i * 240}" y="${event ? 170 : 150}" width="${event ? 40 : 160}" height="${event ? 40 : 80}"/>
    </bpmndi:BPMNShape>`
  })
  return `<?xml version="1.0" encoding="UTF-8"?>
  <bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
    xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI"
    xmlns:dc="http://www.omg.org/spec/DD/20100524/DC"
    id="Definitions_geometry" targetNamespace="http://www.compileflow.org">
    <bpmn:process id="${code}" name="${code}" isExecutable="true">
      <bpmn:startEvent id="Start" name="Start"/>
      ${tasks.join('\n')}
      <bpmn:endEvent id="End" name="End"/>
      ${flows.join('\n')}
    </bpmn:process>
    <bpmndi:BPMNDiagram id="Diagram_geometry">
      <bpmndi:BPMNPlane id="Plane_geometry" bpmnElement="${code}">${shapes.join('\n')}</bpmndi:BPMNPlane>
    </bpmndi:BPMNDiagram>
  </bpmn:definitions>`
}

async function openMemoryDiagnostic(page: Page, model: Model) {
  const code = `diagnostic.geometry.${model.toLowerCase()}`
  const xml = largeFixture(model, code)
  await page.goto('/build')
  return page.evaluate(
    async ({ code, xml, model, targetId }) => {
      const buildPath = '/src/shared/config/buildConfig.ts'
      const mockPath = '/src/shared/api/mockProcessData.ts'
      const routesPath = '/src/routes.tsx'
      const build = await import(/* @vite-ignore */ buildPath)
      if (!build.isOperateMockMode() || build.isStandaloneMode()) {
        throw new Error('This probe requires the local connected/mock Vite build')
      }
      const memory = await import(/* @vite-ignore */ mockPath)
      const draft = memory.createMockProcess({ code, name: code, type: model, xml, tags: [] })
      const { router } = await import(/* @vite-ignore */ routesPath)
      await router.navigate(
        `/build/designer?source=operateProcessCode&processCode=${encodeURIComponent(code)}&modelType=${model.toLowerCase()}`,
        {
          state: {
            publicationDiagnostic: {
              processCode: code,
              revision: draft.revision,
              nodeId: targetId,
              problemCode: 'CF_VALIDATION_002',
              fieldPath: model === 'BPMN' ? 'scriptFormat' : 'action.language',
            },
          },
        }
      )
      return { code, revision: draft.revision, xml: draft.xml }
    },
    { code, xml, model, targetId }
  )
}

async function settledFrames(page: Page): Promise<Frame[]> {
  return page.evaluate(async (id) => {
    await document.fonts.ready
    const frames: Frame[] = []
    const rect = (value: DOMRect): Rect => ({
      x: value.x,
      y: value.y,
      width: value.width,
      height: value.height,
    })
    for (let frame = 0; frame < 32; frame++) {
      await new Promise<void>((resolve) => window.requestAnimationFrame(() => resolve()))
      const canvas = document.querySelector('.x6-graph-scroller')
      const selected = document.querySelector(`.x6-node[data-cell-id="${id}"]`)
      if (!canvas || !selected) throw new Error('Canvas or diagnostic node disappeared')
      const viewport = canvas.getBoundingClientRect()
      const node = selected.getBoundingClientRect()
      frames.push({
        frame,
        viewport: rect(viewport),
        node: rect(node),
        insideViewport:
          node.width > 0 &&
          node.height > 0 &&
          node.left >= viewport.left - 1 &&
          node.top >= viewport.top - 1 &&
          node.right <= viewport.right + 1 &&
          node.bottom <= viewport.bottom + 1,
        zoom: node.width / 160,
      })
    }
    return frames
  }, targetId)
}

for (const model of ['BPMN', 'TBBPM'] as const) {
  test(`publication diagnostic ${model} location remains legible after initial viewport setup`, async ({
    page,
  }) => {
    test.setTimeout(90_000)
    await page.setViewportSize({ width: 1440, height: 1000 })
    await page.addInitScript(() => localStorage.setItem('compileflow:language', 'zh'))
    const blockedApiRequests: string[] = []
    const pageErrors: string[] = []
    page.on('pageerror', (error) => pageErrors.push(error.message))
    await page.route(
      (url) => url.pathname.startsWith('/api/'),
      async (route) => {
        blockedApiRequests.push(
          `${route.request().method()} ${new URL(route.request().url()).pathname}`
        )
        await route.abort('blockedbyclient')
      }
    )

    const draft = await openMemoryDiagnostic(page, model)
    await expect(page.locator('.x6-node')).toHaveCount(100)
    await expect(page.getByText(/发布诊断 · CF_VALIDATION_002/)).toBeVisible()
    await expect(page.locator('.studio-node-summary')).toContainText(targetId)
    await expect(page.locator('.x6-widget-selection-box')).toHaveCount(1)
    const automatic = await settledFrames(page)
    await page.screenshot({
      path: test.info().outputPath(`${model}-automatic.png`),
      fullPage: true,
    })

    // A manual locate is a view-only control. Record it even if automatic
    // positioning was overwritten so the geometry evidence explains the race.
    await page.getByRole('button', { name: '定位节点', exact: true }).click()
    const manual = await settledFrames(page)
    await page.screenshot({ path: test.info().outputPath(`${model}-manual.png`), fullPage: true })
    const retained = await page.evaluate(async (code) => {
      const mockPath = '/src/shared/api/mockProcessData.ts'
      const memory = await import(/* @vite-ignore */ mockPath)
      const result = memory.getMockProcessByCode(code)
      return { code: result.code, revision: result.revision, xml: result.xml }
    }, draft.code)

    await test.info().attach('diagnostic-geometry', {
      body: JSON.stringify(
        {
          model,
          draft: { code: draft.code, revision: draft.revision },
          automatic,
          manual,
          blockedApiRequests,
          pageErrors,
        },
        null,
        2
      ),
      contentType: 'application/json',
    })
    expect(
      blockedApiRequests.filter((request) => request !== 'GET /api/execution-capabilities'),
      'Only shell capability reads may be attempted; every host call stays intercepted'
    ).toEqual([])
    expect(pageErrors).toEqual([])
    expect(retained, 'View navigation must not change the draft').toEqual(draft)
    await expect(page.locator('.modified-indicator')).toHaveCount(0)
    for (const frame of manual.slice(-8)) {
      expect(frame.insideViewport, `manual frame ${frame.frame}`).toBe(true)
      expect(frame.zoom, `manual zoom at frame ${frame.frame}`).toBeGreaterThanOrEqual(0.79)
    }
    for (const frame of automatic.slice(-8)) {
      expect(frame.insideViewport, `automatic frame ${frame.frame}`).toBe(true)
      expect(frame.zoom, `automatic zoom at frame ${frame.frame}`).toBeGreaterThanOrEqual(0.79)
    }
  })
}
