import { expect, type Page, test } from '@playwright/test'

import { assertNoPageErrors, exportDesignerXml, trackErrors } from './journey-helpers'

const TIMEOUT = 20_000
const NODE_CASES = [
  { id: 'defaultTask', type: 'autoTask', name: 'Default task', width: 200, height: 100 },
  { id: 'defaultNote', type: 'note', name: 'Default note', width: 180, height: 120 },
  { id: 'sizedTask', type: 'autoTask', name: 'Custom task', width: 275, height: 135 },
] as const

async function expectCanvasSizes(page: Page) {
  for (const node of NODE_CASES) {
    const cell = page.locator('.x6-node').filter({ hasText: node.name })
    await expect(cell).toHaveCount(1, { timeout: TIMEOUT })
    await expect(cell.locator('foreignObject')).toHaveAttribute('width', String(node.width))
    await expect(cell.locator('foreignObject')).toHaveAttribute('height', String(node.height))
  }
}

async function expectXmlSizes(page: Page, xml: string) {
  const geometries = await page.evaluate((source) => {
    const document = new DOMParser().parseFromString(source, 'text/xml')
    return Array.from(document.querySelectorAll('autoTask, note')).map((element) => {
      const [x, y, width, height] = (element.getAttribute('g') ?? '').split(',').map(Number)
      return { name: element.getAttribute('name') ?? '', x, y, width, height }
    })
  }, xml)
  for (const node of NODE_CASES) {
    expect(geometries.find((geometry) => geometry.name.startsWith(node.name))).toMatchObject({
      width: node.width,
      height: node.height,
    })
  }
}

test('TBBPM clipboard nodes preserve default and custom dimensions after save and reopen', async ({
  page,
}) => {
  const errors = trackErrors(page)
  await page.goto('/build/designer?modelType=tbbpm&source=new')
  await page.waitForURL(
    (url) =>
      url.searchParams.get('source') === 'workspaceProcess' && url.searchParams.has('processId'),
    { timeout: TIMEOUT }
  )
  await expect(page.locator('.x6-graph')).toBeVisible({ timeout: TIMEOUT })
  const originalCount = await page.locator('.x6-node').count()

  // Missing size is an accepted clipboard shape; paste through the normal user action.
  await page.evaluate((nodes) => {
    sessionStorage.setItem(
      'compileflow:designer-clipboard',
      JSON.stringify({
        modelType: 'TBBPM',
        nodes: nodes.map((node, index) => ({
          id: node.id,
          type: node.type,
          name: node.name,
          position: { x: 100 + index * 300, y: 240 },
          ...(node.id === 'sizedTask' ? { size: { width: node.width, height: node.height } } : {}),
          properties: node.type === 'note' ? { comment: node.name } : {},
        })),
        connections: [],
        messages: [],
        timestamp: Date.now(),
      })
    )
  }, NODE_CASES)
  await page.getByRole('button', { name: /粘贴（Ctrl\+V）|Paste \(Ctrl\+V\)/i }).click()
  await expect(page.locator('.x6-node')).toHaveCount(originalCount + NODE_CASES.length, {
    timeout: TIMEOUT,
  })
  await expectCanvasSizes(page)
  await expectXmlSizes(page, await exportDesignerXml(page))

  await page.getByRole('button', { name: /^保存/ }).click()
  await expect(page.getByRole('button', { name: '已保存', exact: true })).toBeVisible()
  await page.reload()
  await expect(page.locator('.x6-node')).toHaveCount(originalCount + NODE_CASES.length, {
    timeout: TIMEOUT,
  })
  await expectCanvasSizes(page)
  await expectXmlSizes(page, await exportDesignerXml(page))
  await assertNoPageErrors(errors)
})
