import { expect, type Page, test } from '@playwright/test'

import { assertNoPageErrors, exportDesignerXml, trackErrors } from './journey-helpers'

const NAMES = [
  'Regional marketing promotion eligibility verification',
  '跨区域订单履约结算复核 Second approval scope',
  'DeliveryReconciliationForCrossRegionMarketingPromotionSettlement',
]
const IDS = ['outer', 'inner', 'deep']

function fixture(model: 'tbbpm' | 'bpmn') {
  function scope(depth: number): string {
    const id = IDS[depth]
    const child = IDS[depth + 1] ?? 'task'
    if (model === 'tbbpm') {
      const body =
        depth < 2
          ? scope(depth + 1)
          : '<scriptTask id="task" name="Receipt review" g="450,1200,200,100"><action type="script" language="qlexpress"><code>1</code></action><transition to="end_deep"/></scriptTask>'
      return (
        '<subBpm id="' +
        id +
        '" name="' +
        NAMES[depth] +
        '" g="' +
        (180 + depth * 100) +
        ',' +
        (100 + depth * 300) +
        ',220,120">' +
        '<start id="start_' +
        id +
        '" g="40,' +
        (450 + depth * 300) +
        ',32,32"><transition to="' +
        child +
        '"/></start>' +
        body +
        '<end id="end_' +
        id +
        '" g="800,' +
        (450 + depth * 300) +
        ',32,32"/>' +
        '<transition to="' +
        (depth ? 'end_' + IDS[depth - 1] : 'end') +
        '"/></subBpm>'
      )
    }
    const body =
      depth < 2
        ? scope(depth + 1)
        : '<scriptTask id="task" name="Receipt review" scriptFormat="qlexpress"><script>1</script></scriptTask>'
    return (
      '<subProcess id="' +
      id +
      '" name="' +
      NAMES[depth] +
      '">' +
      '<startEvent id="start_' +
      id +
      '"/>' +
      body +
      '<endEvent id="end_' +
      id +
      '"/>' +
      '<sequenceFlow id="enter_' +
      id +
      '" sourceRef="start_' +
      id +
      '" targetRef="' +
      child +
      '"/>' +
      '<sequenceFlow id="leave_' +
      id +
      '" sourceRef="' +
      child +
      '" targetRef="end_' +
      id +
      '"/></subProcess>'
    )
  }
  return model === 'tbbpm'
    ? '<bpm code="scope.continuity" name="Scope continuity"><start id="start" g="20,100,32,32"><transition to="outer"/></start>' +
        scope(0) +
        '<end id="end" g="900,100,32,32"/></bpm>'
    : '<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" targetNamespace="urn:scope"><process id="scope.continuity" name="Scope continuity" isExecutable="true"><startEvent id="start"/>' +
        scope(0) +
        '<endEvent id="end"/><sequenceFlow id="enter" sourceRef="start" targetRef="outer"/><sequenceFlow id="leave" sourceRef="outer" targetRef="end"/></process></definitions>'
}

async function settleLayout(page: Page) {
  await page.locator('.studio-editor').evaluate(async (element) => {
    await Promise.all(
      element
        .getAnimations({ subtree: true })
        .filter((animation) => animation.effect?.getTiming().iterations !== Infinity)
        .map((animation) => animation.finished.catch(() => undefined))
    )
  })
}

async function pathMetrics(page: Page) {
  return page.locator('.studio-scope-path').evaluate((element) => {
    const current = element.querySelector<HTMLElement>('[aria-current="location"]')!
    const strip = element.getBoundingClientRect()
    const bounds = current.getBoundingClientRect()
    const editor = element.closest<HTMLElement>('.studio-editor')!
    const canvas = editor.querySelector('.studio-canvas-frame')!.getBoundingClientRect()
    return {
      viewportWidth: innerWidth,
      stripWidth: strip.width,
      currentWidth: bounds.width,
      scrollLeft: element.scrollLeft,
      editorScrollLeft: editor.scrollLeft,
      documentScrollLeft: document.scrollingElement?.scrollLeft,
      canvasLeft: canvas.left,
      canvasRight: canvas.right,
      currentVisible:
        bounds.left >= strip.left - 1 &&
        bounds.right <= strip.right + 1 &&
        bounds.left >= -1 &&
        bounds.right <= innerWidth + 1,
      currentTitle: current.title,
    }
  })
}

for (const [model, language, theme] of [
  ['tbbpm', 'zh', 'light'],
  ['bpmn', 'en', 'dark'],
] as const) {
  test(
    model + ': deep scopes preserve keyboard continuity and visible location',
    async ({ page }) => {
      test.setTimeout(90_000)
      const errors = trackErrors(page)
      const writes: string[] = []
      page.on('request', (request) => {
        if (
          new URL(request.url()).pathname.startsWith('/api/') &&
          !['GET', 'HEAD', 'OPTIONS'].includes(request.method())
        )
          writes.push(request.method())
      })
      await page.addInitScript(
        ({ language, theme }) => {
          localStorage.setItem('compileflow:language', language)
          localStorage.setItem('compileflow:theme', theme)
        },
        { language, theme }
      )
      await page.setViewportSize({ width: 390, height: 900 })
      await page.goto('/build/designer?source=new&modelType=' + model)
      await expect(page).toHaveURL(/processId=/)
      await expect(page.locator('.x6-graph')).toBeVisible()
      const [chooser] = await Promise.all([
        page.waitForEvent('filechooser'),
        (async () => {
          await page.locator('.header-more-btn').click()
          const dialog = page.getByRole('dialog')
          await expect(dialog).toBeVisible()
          await expect(dialog).not.toHaveClass(/ant-zoom-appear/)
          await dialog
            .getByRole('button', {
              name: language === 'zh' ? '导入 XML' : 'Import XML',
              exact: true,
            })
            .click()
        })(),
      ])
      await chooser.setFiles({
        name: 'scope.' + (model === 'tbbpm' ? 'bpm' : 'bpmn'),
        mimeType: 'application/xml',
        buffer: Buffer.from(fixture(model)),
      })
      await expect(page.locator('.x6-node')).toHaveCount(12)
      await page.getByRole('button', { name: /^(适应画布|Fit to canvas)$/ }).click()
      await settleLayout(page)
      const save = page.locator('.header-save-btn')
      if (await save.isEnabled()) await save.click()
      await expect(save).toHaveText(/^(已保存|Saved)$/)
      const original = await exportDesignerXml(page)
      const browse = page.getByRole('button', { name: /^(查看当前作用域|Browse current scope)$/ })
      const path = page.locator('.studio-scope-path')
      await browse.focus()
      for (const name of NAMES) {
        await expect(browse).toBeFocused()
        await browse.press('Enter')
        const item = page.getByRole('menuitem').filter({ hasText: name })
        await expect(item).toBeVisible()
        await item.press('Enter')
        await expect(page.locator('.ant-dropdown:visible')).toHaveCount(0)
        await expect(path.locator('[aria-current="location"]')).toHaveText(name)
        await expect(browse).toBeFocused()
        await settleLayout(page)
        await page.evaluate(
          () =>
            new Promise<void>((resolve) =>
              requestAnimationFrame(() => requestAnimationFrame(() => resolve()))
            )
        )
        await expect(page.locator('.ant-dropdown:visible')).toHaveCount(0)
        await expect.poll(async () => (await pathMetrics(page)).currentVisible).toBe(true)
      }
      const measurements = []
      for (const width of [390, 320, 768, 1440]) {
        await page.setViewportSize({ width, height: 900 })
        await settleLayout(page)
        await expect.poll(async () => (await pathMetrics(page)).currentVisible).toBe(true)
        const metrics = await pathMetrics(page)
        expect(metrics.editorScrollLeft).toBe(0)
        expect(metrics.documentScrollLeft).toBe(0)
        expect(metrics.canvasLeft).toBeGreaterThanOrEqual(-1)
        expect(metrics.canvasRight).toBeLessThanOrEqual(width + 1)
        expect(metrics.currentTitle).toBe(NAMES[2])
        measurements.push(metrics)
        await test
          .info()
          .attach('scope-' + width, { body: await page.screenshot(), contentType: 'image/png' })
      }

      const root = path.getByRole('button', {
        name: language === 'zh' ? '根流程' : 'Process',
        exact: true,
      })
      await root.focus()
      await root.press('Enter')
      await expect(root).toBeFocused()
      await expect(root).toHaveAttribute('aria-current', 'location')
      await page.getByRole('button', { name: /^(搜索节点|Search nodes).*Ctrl\+F/ }).click()
      const dialog = page.getByRole('dialog').filter({ hasText: /搜索节点|Search nodes/ })
      await dialog.getByRole('searchbox', { name: /^(搜索节点|Search nodes)$/ }).fill('deep')
      await dialog.getByRole('searchbox', { name: /^(搜索节点|Search nodes)$/ }).press('Enter')
      await expect(dialog).toBeHidden()
      await expect(path.locator('[aria-current="location"]')).toHaveText(NAMES[2])
      await expect(browse).not.toBeFocused()
      await expect.poll(async () => (await pathMetrics(page)).currentVisible).toBe(true)
      const ancestor = path.getByRole('button', { name: NAMES[0], exact: true })
      await ancestor.focus()
      await ancestor.press('Enter')
      await expect(ancestor).toBeFocused()
      await expect(ancestor).toHaveAttribute('aria-current', 'location')
      expect(await exportDesignerXml(page)).toBe(original)
      await expect(save).toHaveText(/^(已保存|Saved)$/)
      await test.info().attach('scope-evidence', {
        body: JSON.stringify({
          measurements,
          rawErrors: errors.map((error) => error.message),
          writes,
        }),
        contentType: 'application/json',
      })
      expect(writes).toEqual([])
      await assertNoPageErrors(errors)
    }
  )
}
