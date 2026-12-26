import { expect, test } from '@playwright/test'

import { shot } from './journey-helpers'

test('simulation execution logs keep usable ten-row pages after more than fifty events', async ({
  page,
}) => {
  test.setTimeout(60_000)
  const tasks = Array.from({ length: 20 }, (_, index) => {
    const next = index === 19 ? 'end' : `step_${index + 1}`
    return `<scriptTask id="step_${index}" name="Step ${index}" g="${150 + index * 140},40,88,48">
      <action type="script" language="qlexpress"><output target="version_marker" dataType="java.lang.String"/><code><![CDATA["step_${index}"]]></code></action>
      <transition to="${next}"/>
    </scriptTask>`
  }).join('')
  const xml = `<bpm code="review.events" name="Event pagination">
    <var name="version_marker" dataType="java.lang.String" inOutType="return"/>
    <start id="start" name="Start" g="50,50,32,32"><transition to="step_0"/></start>
    ${tasks}
    <end id="end" name="End" g="3100,50,32,32"/>
  </bpm>`
  await page.goto('/build/designer?source=new&modelType=tbbpm')
  await expect(page.locator('.x6-graph')).toBeVisible()
  await page.getByRole('button', { name: '更多操作', exact: true }).click()
  const chooser = page.waitForEvent('filechooser')
  await page.getByRole('menuitem', { name: '导入 XML', exact: false }).click()
  await (
    await chooser
  ).setFiles({
    name: 'event-pagination.bpm',
    mimeType: 'application/xml',
    buffer: Buffer.from(xml),
  })
  await expect(page.locator('.x6-node')).toHaveCount(22)
  await page.getByRole('button', { name: '调试流程', exact: true }).click()
  const debug = page.locator('.flow-debugger-panel')
  await debug.getByRole('button', { name: /开始$/ }).click()
  await expect(debug.getByText('已完成', { exact: true })).toBeVisible({ timeout: 20_000 })
  const events = debug
    .locator('.ant-collapse-item')
    .filter({ has: page.getByText('模拟日志', { exact: true }) })
  await events.getByRole('button', { name: /模拟日志/ }).click()
  await expect(events.locator('tbody tr.ant-table-row')).toHaveCount(10)
  await expect(events.locator('.ant-pagination-options-size-changer')).toHaveCount(0)
  const firstPage = await events.locator('tbody').innerText()
  await events.locator('.ant-pagination-item-2').click()
  await expect(events.locator('.ant-pagination-item-active')).toHaveAttribute('title', '2')
  await expect(events.locator('tbody tr.ant-table-row')).toHaveCount(10)
  expect(await events.locator('tbody').innerText()).not.toBe(firstPage)
  await shot(page, 'debugger-execution-event-pagination')
})
