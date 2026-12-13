import { expect, test } from '@playwright/test'

import { exportDesignerXml, shot } from './journey-helpers'
import { replaceMonacoText } from './monaco-test-helpers'

test.use({ viewport: { width: 1440, height: 1000 } })

for (const modelType of ['tbbpm', 'bpmn'] as const) {
  test.describe(modelType, () => {
    test.beforeEach(async ({ page }) => {
      await page.goto(
        `/build/designer?modelType=${modelType}&source=template&templateId=${modelType === 'tbbpm' ? 'tpl-4' : 'tpl-1'}`
      )
      await expect(page.locator('.x6-node')).toHaveCount(2)
      await expect(page.locator('.x6-edge')).toHaveCount(1)
      await page.getByRole('button', { name: '适应画布', exact: true }).click()
    })

    test(`${modelType} deleting the selected node clears selection and survives undo`, async ({
      page,
    }) => {
      const node = page.locator('.x6-node').last()
      await node.click()
      await expect(page.getByRole('textbox', { name: '节点名称', exact: true })).toBeVisible()

      await node.click({ button: 'right' })
      const remove = page.getByRole('menuitem', { name: /删除/ })
      await expect(remove).toBeVisible()
      await remove.click()
      await expect(page.locator('.x6-node')).toHaveCount(1)
      await expect(page.getByRole('textbox', { name: '节点名称', exact: true })).toBeHidden()
      await expect(page.locator('.studio-flow-overview')).toBeVisible()

      await page.getByRole('button', { name: /撤销/ }).click()
      await expect(page.locator('.x6-node')).toHaveCount(2)
      await expect(page.locator('.x6-edge')).toHaveCount(1)
      await expect(page.locator('.studio-flow-overview')).toBeVisible()
      await expect(page.getByRole('textbox', { name: '节点名称', exact: true })).toBeHidden()
      await shot(page, `${modelType}-deleted-selection-cleared`)
    })

    test(`${modelType} applying XML that removes the selected edge clears its inspector`, async ({
      page,
    }) => {
      const edge = page.locator('.x6-edge').first()
      const point = await edge
        .locator('path')
        .first()
        .evaluate((element) => {
          const path = element as SVGPathElement
          const point = path
            .getPointAtLength(path.getTotalLength() / 2)
            .matrixTransform(path.getScreenCTM()!)
          return { x: point.x, y: point.y }
        })
      await page.mouse.click(point.x, point.y)
      await expect(page.locator('.edge-info-block')).toBeVisible()

      const exported = await exportDesignerXml(page)
      const xml = await page.evaluate((value) => {
        const document = new DOMParser().parseFromString(value, 'application/xml')
        const removed = new Set(['transition', 'sequenceFlow', 'incoming', 'outgoing', 'BPMNEdge'])
        for (const element of [...document.getElementsByTagName('*')]) {
          if (removed.has(element.localName)) element.remove()
        }
        return new XMLSerializer().serializeToString(document)
      }, exported)
      await page.getByTestId('designer-tab-xml').click()
      await replaceMonacoText(page.locator('.xml-code-editor-panel .monaco-editor'), xml)
      await page.getByRole('button', { name: '应用到画布', exact: true }).click()
      await page.getByTestId('designer-tab-visual').click()
      await expect(page.locator('.x6-node')).toHaveCount(2)
      await expect(page.locator('.x6-edge')).toHaveCount(0)
      await expect(page.locator('.edge-info-block')).toBeHidden()
      await expect(page.locator('.studio-flow-overview')).toBeVisible()
      await page.getByRole('button', { name: /撤销/ }).click()
      await expect(page.locator('.x6-edge')).toHaveCount(1)
      await expect(page.locator('.studio-flow-overview')).toBeVisible()
      // Undo restores the edge, but must not resurrect its old inspector selection.
      await expect(page.locator('.edge-info-block')).toBeHidden()
      await shot(page, `${modelType}-xml-replacement-selection-cleared`)
    })
  })
}
