import { expect, test, type Locator, type Page } from '@playwright/test'

import { exportDesignerXml } from './journey-helpers'

async function addNode(page: Page, label: string) {
  const count = await page.locator('.x6-node').count()
  await page.getByRole('button', { name: `点击或拖拽添加节点：${label}`, exact: true }).click()
  await expect(page.locator('.x6-node')).toHaveCount(count + 1)
  await expect(page.getByRole('textbox', { name: '节点名称', exact: true })).toHaveValue(label)
}

async function visibleInside(field: Locator) {
  return field.evaluate((element) => {
    const bounds = element.getBoundingClientRect()
    const panel = element.closest('.right-panel-content')!.getBoundingClientRect()
    return (
      bounds.top >= panel.top - 1 &&
      bounds.bottom <= panel.bottom + 1 &&
      bounds.left >= panel.left - 1 &&
      bounds.right <= panel.right + 1
    )
  })
}

async function openRoutingFixture(page: Page, kind: 'exclusive' | 'inclusive') {
  await page.goto('/build/designer?modelType=tbbpm&source=new')
  await page.waitForURL(
    (url) =>
      url.searchParams.get('source') === 'workspaceProcess' && url.searchParams.has('processId')
  )
  await expect(page.locator('.x6-graph')).toBeVisible()
  const [chooser] = await Promise.all([
    page.waitForEvent('filechooser'),
    (async () => {
      await page.locator('.header-more-btn').click()
      await page.getByText('导入 XML', { exact: true }).click()
    })(),
  ])
  await chooser.setFiles({
    name: 'routing.bpm',
    mimeType: 'application/xml',
    buffer: Buffer.from(`<bpm code="routing.review" name="Routing review">
      <var name="remaining" dataType="java.lang.Integer" inOutType="param"/>
      <start id="start"><transition to="task"/></start>
      <${kind} id="task" name="Routing"><transition to="delivery_confirmation_completed_long_target_identifier" condition="remaining &gt; 0"/><transition to="manual_review_required_for_special_case" condition="remaining == 0"/></${kind}>
      <end id="delivery_confirmation_completed_long_target_identifier" name="Order confirmation"/>
      <end id="manual_review_required_for_special_case" name="Manual review"/>
    </bpm>`),
  })
  await expect(page.locator('.ant-message-notice').filter({ hasText: 'XML 已导入' })).toBeVisible()
  await selectRoutingGateway(page)
}

async function selectRoutingGateway(page: Page) {
  await page.getByRole('button', { name: '搜索节点（Ctrl+F）' }).click()
  const search = page.getByRole('dialog').filter({ hasText: '搜索节点' })
  await search.getByRole('searchbox', { name: '搜索节点' }).fill('task')
  await search
    .locator('.node-search-result-item')
    .filter({
      has: page.locator('.node-search-meta-code').filter({ hasText: /^task$/ }),
    })
    .click()
}

async function routingTransitions(page: Page) {
  const xml = await exportDesignerXml(page)
  return page.evaluate((source) => {
    const xml = new DOMParser().parseFromString(source, 'text/xml')
    const gateway = [...xml.querySelectorAll('exclusive, inclusive')].find(
      (element) => element.getAttribute('id') === 'task'
    )
    return [...(gateway?.querySelectorAll('transition') ?? [])].map((element) => ({
      target: element.getAttribute('to'),
      condition: element.getAttribute('condition'),
    }))
  }, xml)
}

for (const kind of ['exclusive', 'inclusive'] as const) {
  test(`${kind}: long branch identities, readable expressions and saved routing order`, async ({
    page,
  }) => {
    test.setTimeout(60_000)
    await page.setViewportSize({ width: 1440, height: 900 })
    await openRoutingFixture(page, kind)
    const panel = page.locator('.tbbpm-designer-right-sider')
    const first = panel.getByRole('group', { name: /Order confirmation/ })
    const second = panel.getByRole('group', { name: /Manual review/ })
    const condition = first.getByRole('textbox', { name: /^条件表达式/ })
    await expect(first).toContainText('delivery_confirmation_completed_long_target_identifier')
    await expect(second).toContainText('manual_review_required_for_special_case')
    for (const width of [1440, 390, 320]) {
      await page.setViewportSize({ width, height: 900 })
      // Crossing into the compact layout collapses both docks on ResizeObserver delivery.
      // At 320px we stay in that layout and the inspector must remain open.
      if (width === 390) {
        await page.getByRole('button', { name: '展开属性面板', exact: true }).click()
      }
      await condition.scrollIntoViewIfNeeded()
      await expect
        .poll(async () => (await condition.boundingBox())?.width ?? 0)
        .toBeGreaterThan(170)
      await expect
        .poll(() =>
          panel
            .locator('.right-panel-content')
            .evaluate((element) => element.scrollWidth <= element.clientWidth + 2)
        )
        .toBe(true)
      await condition.fill('remaining > 10 && remaining < 100000')
      await expect(condition).toHaveValue('remaining > 10 && remaining < 100000')
      await test.info().attach(`routing-${width}`, {
        body: await page.screenshot(),
        contentType: 'image/png',
      })
    }
    await page.setViewportSize({ width: 1440, height: 900 })
    const expand = page.getByRole('button', { name: '展开属性面板', exact: true })
    if (await expand.isVisible()) await expand.click()
    if (kind === 'exclusive') {
      await first.getByRole('button', { name: /^延后求值/ }).click()
      await expect(panel.locator('.routing-branch').first()).toContainText('Manual review')
    } else {
      await expect(panel.getByRole('button', { name: /^延后求值/ })).toHaveCount(0)
    }
    await page.getByRole('button', { name: /^保存/ }).click()
    await expect(page.getByRole('button', { name: '已保存', exact: true })).toBeVisible()
    const expected = [
      {
        target: 'delivery_confirmation_completed_long_target_identifier',
        condition: 'remaining > 10 && remaining < 100000',
      },
      { target: 'manual_review_required_for_special_case', condition: 'remaining == 0' },
    ]
    if (kind === 'exclusive') expected.reverse()
    expect(await routingTransitions(page)).toEqual(expected)
    await page.reload()
    await expect(page.locator('.x6-graph')).toBeVisible()
    await selectRoutingGateway(page)
    await expect(condition).toHaveValue('remaining > 10 && remaining < 100000')
    expect(await routingTransitions(page)).toEqual(expected)
  })
}

for (const model of ['tbbpm', 'bpmn'] as const) {
  test(`${model}: primary properties, mapping width and selection scroll ownership`, async ({
    page,
  }) => {
    test.setTimeout(60_000)
    const task = model === 'tbbpm' ? '自动任务' : '服务任务'
    await page.setViewportSize({ width: 1440, height: 900 })
    await page.goto(`/build/designer?modelType=${model}&source=new`)
    await page.waitForURL(
      (url) =>
        url.searchParams.get('source') === 'workspaceProcess' && url.searchParams.has('processId')
    )
    await expect(page.locator('.x6-graph')).toBeVisible()
    const panel = page.locator(`.${model}-designer-right-sider`)
    const scroll = panel.locator('.right-panel-content')
    await addNode(page, task)
    const className = panel.getByRole('textbox', { name: 'Java 类名', exact: true })
    const method = panel.getByRole('textbox', { name: '方法名（可选）', exact: true })
    await expect.poll(() => visibleInside(className)).toBe(true)
    await expect.poll(() => visibleInside(method)).toBe(true)
    await className.fill('example.ReceiptService')
    await method.fill('receive')
    await test.info().attach('primary-properties', {
      body: await page.screenshot(),
      contentType: 'image/png',
    })

    await addNode(page, model === 'tbbpm' ? '等待任务' : '接收任务')
    await panel.getByRole('button', { name: /添加回调字段/ }).click()
    const source = panel.getByRole('textbox', { name: '回调字段', exact: true })
    const target = panel.getByRole('combobox', { name: '流程变量', exact: true })
    const row = panel.locator('.wait-output-row')
    const select = target.locator(
      'xpath=ancestor::*[contains(concat(" ", normalize-space(@class), " "), " ant-select ")][1]'
    )
    await source.fill('receiptOrderDeliveryConfirmation')
    for (const width of [1440, 390]) {
      await page.setViewportSize({ width, height: width === 390 ? 844 : 900 })
      const toggle = page.getByRole('button', { name: '展开属性面板' })
      if (width === 390) {
        await expect
          .poll(async () => (await toggle.isVisible()) || (await row.isVisible()))
          .toBe(true)
        if (await toggle.isVisible()) await toggle.click()
      }
      await source.scrollIntoViewIfNeeded()
      await expect.poll(async () => (await source.boundingBox())?.width ?? 0).toBeGreaterThan(150)
      await expect.poll(async () => (await select.boundingBox())?.width ?? 0).toBeGreaterThan(150)
      const sourceBox = (await source.boundingBox())!
      const targetBox = (await select.boundingBox())!
      expect(targetBox.y).toBeGreaterThan(sourceBox.y + sourceBox.height)
      await expect(source).toHaveValue('receiptOrderDeliveryConfirmation')
      const collapse = panel.getByRole('button', { name: '收起属性面板', exact: true })
      await expect(collapse).toBeVisible()
      await expect
        .poll(async () => {
          const button = (await collapse.boundingBox())!
          const content = (await scroll.boundingBox())!
          return button.y + button.height <= content.y + 1
        })
        .toBe(true)
      const addMapping = panel.getByRole('button', { name: /添加回调字段/ })
      await addMapping.scrollIntoViewIfNeeded()
      await addMapping.click({ trial: true })
      await expect
        .poll(() => page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1))
        .toBe(true)
      await test.info().attach(`callback-mapping-${width}`, {
        body: await page.screenshot(),
        contentType: 'image/png',
      })
    }

    await page.setViewportSize({ width: 1440, height: 900 })
    await source.scrollIntoViewIfNeeded()
    const previousScroll = await scroll.evaluate((element) => element.scrollTop)
    expect(previousScroll).toBeGreaterThan(100)
    await source.fill('receiptUpdated')
    await expect(source).toBeFocused()
    await expect.poll(() => scroll.evaluate((element) => element.scrollTop)).toBeGreaterThan(100)
    await addNode(page, task)
    await expect.poll(() => scroll.evaluate((element) => element.scrollTop)).toBeLessThanOrEqual(1)
    await expect
      .poll(() => visibleInside(panel.getByRole('textbox', { name: '节点名称', exact: true })))
      .toBe(true)
    await expect.poll(() => visibleInside(className)).toBe(true)
    await test.info().attach('new-selection-at-top', {
      body: await page.screenshot(),
      contentType: 'image/png',
    })
  })
}
