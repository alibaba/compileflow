import { expect, test } from '@playwright/test'

const COUNT = 65

function invalidProcess(model: 'tbbpm' | 'bpmn') {
  const id = (index: number) => 'invalid_' + index.toString().padStart(3, '0')
  if (model === 'tbbpm') {
    return (
      '<bpm code="validation.pagination" name="Validation pagination">' +
      '<start id="start" g="0,0,32,32"><transition to="' +
      id(0) +
      '"/></start>' +
      Array.from(
        { length: COUNT },
        (_, i) =>
          '<autoTask id="' +
          id(i) +
          '" name="Invalid task ' +
          i +
          '" g="' +
          [40 + (i % 10) * 180, 40 + Math.floor(i / 10) * 100, 120, 48].join(',') +
          '"><transition to="' +
          (i === COUNT - 1 ? 'end' : id(i + 1)) +
          '"/></autoTask>'
      ).join('') +
      '<end id="end" g="1800,800,32,32"/></bpm>'
    )
  }

  return (
    '<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" targetNamespace="urn:validation:pagination">' +
    '<bpmn:process id="validation.pagination" name="Validation pagination" isExecutable="true">' +
    '<bpmn:startEvent id="start"/>' +
    Array.from(
      { length: COUNT },
      (_, i) => '<bpmn:serviceTask id="' + id(i) + '" name="Invalid task ' + i + '"/>'
    ).join('') +
    '<bpmn:endEvent id="end"/>' +
    Array.from(
      { length: COUNT + 1 },
      (_, i) =>
        '<bpmn:sequenceFlow id="edge_' +
        i +
        '" sourceRef="' +
        (i === 0 ? 'start' : id(i - 1)) +
        '" targetRef="' +
        (i === COUNT ? 'end' : id(i)) +
        '"/>'
    ).join('') +
    '</bpmn:process></bpmn:definitions>'
  )
}

for (const model of ['tbbpm', 'bpmn'] as const) {
  test(
    model + ' validation pages retain every issue and reveal the final target',
    async ({ page }) => {
      test.setTimeout(60_000)
      page.setDefaultTimeout(12_000)
      await page.setViewportSize({ width: 1440, height: 900 })
      await page.addInitScript(() => localStorage.setItem('compileflow:language', 'zh'))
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
        name: 'validation-pagination.' + (model === 'tbbpm' ? 'bpm' : 'bpmn'),
        mimeType: 'application/xml',
        buffer: Buffer.from(invalidProcess(model)),
      })
      await expect(page.locator('.x6-node')).toHaveCount(COUNT + 2)
      await page.getByRole('button', { name: '验证流程', exact: true }).click()
      const panel = page.locator('.validation-result-panel')
      const pager = panel.getByRole('group', { name: '错误', exact: true })
      const next = pager.getByRole('button', { name: '下一页', exact: true })
      const previous = pager.getByRole('button', { name: '上一页', exact: true })
      const issues = panel.locator('.validation-issue-item')
      const references = panel.locator('.issue-nodes .ant-tag')
      const collected: string[] = []

      await expect(panel.locator('.panel-header-count')).toContainText(String(COUNT))
      await expect(previous).toBeDisabled()
      for (const [index, expected] of [30, 30, 5].entries()) {
        await expect(pager).toContainText(
          `${index * 30 + 1}–${Math.min((index + 1) * 30, COUNT)} / ${COUNT} 项`
        )
        await expect(issues).toHaveCount(expected)
        collected.push(...(await references.allTextContents()))
        if (index < 2) {
          await next.focus()
          await next.press('Enter')
        }
      }
      await expect(next).toBeDisabled()
      expect(new Set(collected)).toEqual(
        new Set(Array.from({ length: COUNT }, (_, i) => 'invalid_' + i.toString().padStart(3, '0')))
      )
      expect(collected).toHaveLength(COUNT)

      await page.setViewportSize({ width: 390, height: 900 })
      const expand = page.getByRole('button', { name: '展开属性面板', exact: true })
      if (await expand.isVisible()) await expand.click()
      await expect(pager).toContainText('61–65 / 65 项')
      const issue = issues.last()
      const targetId = 'invalid_' + (COUNT - 1).toString().padStart(3, '0')
      await expect(issue.locator('.issue-nodes .ant-tag')).toHaveText(targetId, {
        useInnerText: true,
      })
      const node = page.locator('.x6-node[data-cell-id="' + targetId + '"]')
      await issue.focus()
      await issue.press('Enter')
      await expect(node.locator('.x6-highlight-stroke')).toHaveCount(1)
      await expect(expand).toBeFocused()
      await expect
        .poll(() =>
          node.evaluate((element) => {
            const r = element.getBoundingClientRect()
            return (
              document
                .elementFromPoint(r.x + r.width / 2, r.y + r.height / 2)
                ?.closest('.x6-node') === element
            )
          })
        )
        .toBe(true)
      await expand.press('Enter')
      await expect(pager).toContainText('61–65 / 65 项')
      await panel.getByRole('button', { name: /重新验证/ }).click()
      await expect(pager).toContainText('1–30 / 65 项')
      await expect(issues).toHaveCount(30)
      await expect(previous).toBeDisabled()
      expect(writes).toEqual([])
    }
  )
}
