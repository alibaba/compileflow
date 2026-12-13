import { readFile } from 'node:fs/promises'
import { fileURLToPath } from 'node:url'

import { expect, test } from '@playwright/test'

const orderFlow = fileURLToPath(
  new URL(
    '../../../examples/spring-boot-order-fulfillment/src/main/resources/flows/order-pricing.bpm',
    import.meta.url
  )
)

test.use({ viewport: { width: 1560, height: 980 } })

test('editing the reordered platinum branch after switching documents leaves gold intact', async ({
  page,
}) => {
  test.setTimeout(60_000)
  await page.goto('/build/designer?source=new&modelType=tbbpm')
  await expect(page.locator('.x6-graph')).toBeVisible()
  await page.locator('.header-more-btn').click()
  const chooser = page.waitForEvent('filechooser')
  await page.getByRole('menuitem', { name: /导入 XML/ }).click()
  await (await chooser).setFiles(orderFlow)
  await expect(page.locator('.x6-node')).toHaveCount(8)
  await page.getByRole('button', { name: '适应画布', exact: true }).click()
  const edge = page.locator('.x6-edge[data-cell-id="transition_1"] path').first()
  const point = () =>
    edge.evaluate((element) => {
      const path = element as SVGPathElement
      for (let i = 0.3; i < 0.95; i += 0.05) {
        const p = path
          .getPointAtLength(path.getTotalLength() * i)
          .matrixTransform(path.getScreenCTM()!)
        if (document.elementFromPoint(p.x, p.y)?.closest('.x6-edge') === path.closest('.x6-edge'))
          return { x: p.x, y: p.y }
      }
      return null
    })
  await expect.poll(point).not.toBeNull()
  const p = (await point())!
  await page.mouse.click(p.x, p.y)
  const field = page.locator('textarea[aria-label="条件表达式"]')
  await expect(field).toHaveValue(/PLATINUM/)
  await page.getByRole('button', { name: '延后求值', exact: true }).click()
  await expect(field).toHaveValue(/PLATINUM/)
  const save = page.locator('.header-save-btn')
  if (await save.isEnabled()) await save.click()
  await expect(save).toHaveText('已保存')
  const orderUrl = page.url()
  await page.getByRole('button', { name: /^(返回工作区|返回构建)$/ }).click()
  await page.getByRole('button', { name: '使用 TBBPM 问候示例' }).click()
  await expect(page.locator('.x6-graph')).toBeVisible()
  await page.locator('.document-session-open[title="Order Pricing"]').click()
  await expect(page).toHaveURL(orderUrl)
  await expect(page.locator('.x6-node')).toHaveCount(8)
  await expect(field).toHaveValue('customerTier.equals("PLATINUM")')
  await expect(page.locator('.edge-info-block')).toContainText('platinumDiscount')
  await expect(page.locator('.x6-edge-selected')).toHaveAttribute('data-cell-id', 'transition_2')
  await field.fill('customerTier.equals("NEW_PLATINUM")')
  await field.press('Tab')
  if (await save.isEnabled()) await save.click()
  await expect(save).toHaveText('已保存')
  await page.reload()
  await expect(page.locator('.x6-node')).toHaveCount(8)
  await page.locator('.header-more-btn').click()
  const download = page.waitForEvent('download')
  await page.getByText(/^(导出 XML|Export XML)$/).click()
  const xml = await readFile(await (await download).path(), 'utf8')
  const pairs = await page.evaluate(
    (xml) =>
      Array.from(
        new DOMParser()
          .parseFromString(xml, 'application/xml')
          .querySelectorAll('exclusive[id="tierRoute"] > transition')
      ).map((t) => [t.getAttribute('to'), t.getAttribute('condition')]),
    xml
  )
  expect(pairs.slice(0, 2)).toEqual([
    ['goldDiscount', 'customerTier.equals("GOLD")'],
    ['platinumDiscount', 'customerTier.equals("NEW_PLATINUM")'],
  ])
})
