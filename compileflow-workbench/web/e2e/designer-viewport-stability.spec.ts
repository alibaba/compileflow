import { expect, test, type Page } from '@playwright/test'

interface ViewportSample {
  centerX: number
  centerY: number
  scale: number
  width: number
  height: number
  left: number
  top: number
}

async function stableViewport(page: Page): Promise<ViewportSample> {
  return page.locator('.x6-graph-scroller').evaluate(async (element) => {
    const deadline = performance.now() + 5000
    let previous: number[] | undefined
    let stableFrames = 0
    while (performance.now() < deadline) {
      await new Promise(requestAnimationFrame)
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
        bounds.left,
        bounds.top,
      ]
      stableFrames =
        previous && current.every((value, index) => Math.abs(value - previous![index]) < 1e-7)
          ? stableFrames + 1
          : 0
      previous = current
      if (stableFrames >= 8) {
        return {
          centerX: current[0],
          centerY: current[1],
          scale: current[2],
          width: current[3],
          height: current[4],
          left: current[5],
          top: current[6],
        }
      }
    }
    throw new Error('The canvas viewport did not settle')
  })
}

function expectSameCamera(actual: ViewportSample, expected: ViewportSample) {
  expect(actual.scale).toBeCloseTo(expected.scale, 7)
  // Browser scroll positions quantize to screen pixels, never accumulate per resize frame.
  expect(Math.abs(actual.centerX - expected.centerX) * expected.scale).toBeLessThanOrEqual(1)
  expect(Math.abs(actual.centerY - expected.centerY) * expected.scale).toBeLessThanOrEqual(1)
}

async function openTemplate(page: Page) {
  await page.goto('/build/designer?modelType=tbbpm&source=template&templateId=tpl-2')
  await expect(page.locator('.x6-node')).toHaveCount(3)
  await page.evaluate(() => document.fonts.ready)
  return stableViewport(page)
}

async function switchView(page: Page, view: 'visual' | 'split') {
  await page.getByTestId(`designer-tab-${view}`).click()
  return stableViewport(page)
}

test.beforeEach(async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('compileflow:theme', 'dark'))
})

test('fresh template keeps all nodes and its world center across repeated split layouts', async ({
  page,
}) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  const initial = await openTemplate(page)
  const samples = [initial]

  for (let round = 0; round < 3; round += 1) {
    for (const view of ['split', 'visual'] as const) {
      const sample = await switchView(page, view)
      samples.push(sample)
      expectSameCamera(sample, initial)
      for (const node of await page.locator('.x6-node').all()) {
        await expect(node).toBeInViewport({ ratio: 1 })
      }
    }
  }
  await test.info().attach('viewport-round-trips', {
    body: JSON.stringify(samples, null, 2),
    contentType: 'application/json',
  })
})

test('user pan and zoom survive split layouts and a resize while Code hides the canvas', async ({
  page,
}) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  await openTemplate(page)
  await switchView(page, 'split')
  const beforeUserInput = await switchView(page, 'visual')
  for (let step = 0; step < 3; step += 1) {
    await page.getByRole('button', { name: /^(放大|Zoom in)$/ }).click()
  }
  const zoomed = await stableViewport(page)
  expect(zoomed.scale).toBeGreaterThan(beforeUserInput.scale + 0.2)

  const canvas = await page.locator('.x6-graph-scroller').boundingBox()
  expect(canvas).toBeTruthy()
  const origin = { x: canvas!.x + canvas!.width * 0.55, y: canvas!.y + canvas!.height * 0.75 }
  await page.mouse.move(origin.x, origin.y)
  await page.mouse.down()
  await page.mouse.move(origin.x + 83, origin.y - 41, { steps: 8 })
  await page.mouse.up()
  const panned = await stableViewport(page)
  expect(Math.abs(panned.centerX - zoomed.centerX) * zoomed.scale).toBeGreaterThan(50)
  expect(Math.abs(panned.centerY - zoomed.centerY) * zoomed.scale).toBeGreaterThan(20)

  const samples = [panned]
  for (let round = 0; round < 3; round += 1) {
    for (const view of ['split', 'visual'] as const) {
      const sample = await switchView(page, view)
      samples.push(sample)
      expectSameCamera(sample, panned)
    }
  }

  await page.getByTestId('designer-tab-xml').click()
  await expect(page.locator('.unified-designer-canvas-pane')).toBeHidden()
  await page.setViewportSize({ width: 1200, height: 800 })
  await expect(page.locator('.unified-designer-canvas-pane')).toHaveJSProperty('clientWidth', 0)
  const afterHiddenResize = await switchView(page, 'visual')
  samples.push(afterHiddenResize)
  expectSameCamera(afterHiddenResize, panned)
  await test.info().attach('user-camera-and-hidden-resize', {
    body: JSON.stringify(samples, null, 2),
    contentType: 'application/json',
  })
})

test('compact docks and vertical split preserve the initial fitted camera', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  const initial = await openTemplate(page)
  await expect(page.locator('.studio-editor')).toHaveClass(/studio-compact/)
  await expect(page.locator('#studio-dock-left')).toHaveAttribute('aria-hidden', 'true')
  await expect(page.locator('#studio-dock-right')).toHaveAttribute('aria-hidden', 'true')

  await page.locator('.sider-float-trigger--left').click()
  await expect(page.locator('#studio-dock-left')).toHaveAttribute('aria-hidden', 'false')
  await page.locator('.sider-float-trigger--right').click()
  await expect(page.locator('#studio-dock-left')).toHaveAttribute('aria-hidden', 'true')
  await expect(page.locator('#studio-dock-right')).toHaveAttribute('aria-hidden', 'false')
  await page.locator('.sider-collapse-trigger--right').click()
  expectSameCamera(await stableViewport(page), initial)

  for (let round = 0; round < 2; round += 1) {
    expectSameCamera(await switchView(page, 'split'), initial)
    expectSameCamera(await switchView(page, 'visual'), initial)
  }
  await page.setViewportSize({ width: 1440, height: 900 })
  expectSameCamera(await stableViewport(page), initial)
})
