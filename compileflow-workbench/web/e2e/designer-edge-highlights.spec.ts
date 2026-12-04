import { writeFile } from 'node:fs/promises'

import { expect, test } from '@playwright/test'

for (const model of [
  { type: 'tbbpm', template: 'tpl-4' },
  { type: 'bpmn', template: 'tpl-1' },
]) {
  for (const cleanup of ['reset', 'panel'] as const) {
    test(`${model.type} debug ${cleanup} restores the original edge style`, async ({
      page,
    }, testInfo) => {
      await page.goto(
        `/build/designer?modelType=${model.type}&source=template&templateId=${model.template}`
      )
      await expect(page.locator('.x6-node')).toHaveCount(2, { timeout: 20_000 })
      const edge = page.locator('.x6-edge').first()
      const line = edge.locator(':scope > path').last()
      const read = () =>
        line.evaluate((element) => ({
          stroke: getComputedStyle(element).stroke,
          strokeWidth: getComputedStyle(element).strokeWidth,
          strokeAttribute: element.getAttribute('stroke'),
          widthAttribute: element.getAttribute('stroke-width'),
        }))
      const selectEdge = async () => {
        const point = await line.evaluate((element) => {
          const path = element as SVGPathElement
          const middle = path.getPointAtLength(path.getTotalLength() / 2)
          const screen = new DOMPoint(middle.x, middle.y).matrixTransform(path.getScreenCTM()!)
          return { x: screen.x, y: screen.y }
        })
        await page.mouse.click(point.x, point.y)
        await expect(edge).toHaveClass(/x6-edge-selected/)
      }
      const before = await read()
      expect(before.strokeWidth).toBe('2px')
      await selectEdge()
      const selectedBefore = await read()
      const start = page.locator('.x6-node').filter({ hasText: 'Start' })
      await start.click({ button: 'right' })
      await page.getByRole('menuitem', { name: '设置断点' }).click()
      const panel = page.locator('.flow-debugger-panel')
      await panel.getByRole('button', { name: /开始$/ }).click()
      await expect(panel.getByText('已暂停', { exact: true })).toBeVisible()
      await panel.getByRole('button', { name: /单步$/ }).click()
      await expect(line).toHaveAttribute('stroke', 'var(--color-primary, #6b57ff)')
      const highlighted = await read()
      if (cleanup === 'reset') await panel.getByRole('button', { name: /重置$/ }).click()
      else await page.locator('.right-panel-tabs').getByText('属性', { exact: true }).click()
      await expect(page.locator('.x6-node .x6-highlight-stroke')).toHaveCount(0)
      const after = await read()
      await selectEdge()
      const selectedAfter = await read()
      await writeFile(
        testInfo.outputPath('edge-styles.json'),
        JSON.stringify(
          {
            before,
            selectedBefore,
            highlighted,
            after,
            selectedAfter,
            edgeMarkup: await edge.innerHTML(),
          },
          null,
          2
        )
      )
      await page.locator('.x6-graph-scroller').screenshot({
        path: testInfo.outputPath('edge-after-reset.png'),
      })
      expect(after).toEqual(before)
      expect(selectedAfter).toEqual(selectedBefore)
    })
  }
}
