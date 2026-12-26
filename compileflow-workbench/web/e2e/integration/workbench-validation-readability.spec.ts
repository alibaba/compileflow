import { expect, test } from '@playwright/test'

const nodeId = 'task_order_confirmation_notification_after_international_shipment_review'
const nodeName = 'InternationalOrderConfirmationNotificationAndShipmentStatusSynchronization'

function definition(model: 'tbbpm' | 'bpmn') {
  if (model === 'tbbpm') {
    return [
      '<bpm code="validation.readability" name="Validation readability">',
      '<start id="start" name="入口" g="40,40,32,32"><transition to="end"/></start>',
      '<end id="end" name="结束" g="340,40,32,32"/>',
      '<autoTask id="' + nodeId + '" name="' + nodeName + '" g="180,180,160,56">',
      '<transition to="' + nodeId + '"/></autoTask></bpm>',
    ].join('\n')
  }
  return [
    '<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"',
    'targetNamespace="http://www.compileflow.org">',
    '<process id="validation.readability" name="Validation readability" isExecutable="true">',
    '<startEvent id="start" name="入口"/><endEvent id="end" name="结束"/>',
    '<sequenceFlow id="start_to_end" sourceRef="start" targetRef="end"/>',
    '<serviceTask id="' + nodeId + '" name="' + nodeName + '"/>',
    '<sequenceFlow id="review_again" sourceRef="' + nodeId + '" targetRef="' + nodeId + '"/>',
    '</process></definitions>',
  ].join('\n')
}

for (const model of ['tbbpm', 'bpmn'] as const) {
  for (const theme of ['light', 'dark'] as const) {
    test(
      model +
        ' ' +
        theme +
        ' validation keeps long references readable and reveals keyboard targets',
      async ({ page }) => {
        await page.setViewportSize({ width: 1440, height: 900 })
        await page.addInitScript((theme) => {
          localStorage.setItem('compileflow:language', 'zh')
          localStorage.setItem('compileflow:theme', theme)
        }, theme)
        const writes: string[] = []
        await page.route('**/api/**', async (route) => {
          if (route.request().method() === 'GET') {
            await route.continue()
          } else {
            writes.push(route.request().method() + ' ' + new URL(route.request().url()).pathname)
            await route.abort()
          }
        })
        await page.goto('/build/designer?source=new&modelType=' + model)
        await expect(page.locator('.x6-graph')).toBeVisible()
        await page.locator('.header-more-btn').click()
        const choosing = page.waitForEvent('filechooser')
        await page.getByRole('menuitem', { name: /导入 XML/ }).click()
        await (
          await choosing
        ).setFiles({
          name: 'validation-readability.' + (model === 'tbbpm' ? 'bpm' : 'bpmn'),
          mimeType: 'application/xml',
          buffer: Buffer.from(definition(model)),
        })
        const node = page.locator('.x6-node[data-cell-id="' + nodeId + '"]')
        await expect(node).toBeVisible()
        await page.getByRole('button', { name: '验证流程', exact: true }).click()
        const panel = page.locator('.validation-result-panel')
        const sider = page.locator('#studio-dock-right')
        const expand = page.getByRole('button', { name: '展开属性面板', exact: true })
        const issue = panel.locator('.validation-issue-item').filter({ hasText: nodeName }).first()

        for (const width of [1440, 768, 390]) {
          await page.setViewportSize({ width, height: 900 })
          if (width < 960)
            await expect(page.locator('.studio-editor')).toHaveClass(/studio-compact/)
          if (await expand.isVisible()) await expand.click()
          await expect(sider).toHaveAttribute('aria-hidden', 'false')
          await expect(issue).toBeVisible()
          await expect(
            panel.locator('.issue-nodes .ant-tag').filter({ hasText: nodeId }).first()
          ).toHaveText(nodeId)
          await expect
            .poll(() =>
              panel.evaluate((element) =>
                [...element.querySelectorAll('.panel-content, .validation-issue-item')].every(
                  (item) => item.clientWidth > 0 && item.scrollWidth <= item.clientWidth + 1
                )
              )
            )
            .toBe(true)

          for (const key of ['Enter', 'Space']) {
            await issue.focus()
            await issue.press(key)
            await expect(node.locator('.x6-highlight-stroke')).toHaveCount(1)
            if (width < 960) {
              await expect(sider).toHaveAttribute('aria-hidden', 'true')
              await expect(expand).toBeFocused()
            } else {
              await expect(sider).toHaveAttribute('aria-hidden', 'false')
              await expect(issue).toBeFocused()
            }
            await expect
              .poll(() =>
                node.evaluate((element) => {
                  const rect = element.getBoundingClientRect()
                  const hit = document.elementFromPoint(
                    rect.left + rect.width / 2,
                    rect.top + rect.height / 2
                  )
                  return hit?.closest('.x6-node') === element
                })
              )
              .toBe(true)
            if (width < 960) {
              await expand.press('Enter')
              await expect(sider).toHaveAttribute('aria-hidden', 'false')
              await expect(issue).toBeVisible()
            }
          }

          await panel.getByRole('button', { name: /重新验证|重新校验|验证/ }).click()
          await expect(sider).toHaveAttribute('aria-hidden', 'false')
          await expect(issue).toBeVisible()
        }
        expect(writes).toEqual([])
      }
    )
  }
}
