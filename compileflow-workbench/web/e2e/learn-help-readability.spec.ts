import { readFile } from 'node:fs/promises'

import { expect, test, type Locator } from '@playwright/test'

async function inlineCodeContrast(codes: Locator) {
  return codes.evaluateAll((elements) => {
    const channels = (color: string) => (color.match(/[\d.]+/g) ?? []).map(Number)
    const composite = (foreground: number[], background: number[]) => {
      const alpha = foreground[3] ?? 1
      return foreground
        .slice(0, 3)
        .map((value, index) => value * alpha + background[index] * (1 - alpha))
    }
    const luminance = (color: number[]) =>
      color
        .map((value) => value / 255)
        .map((value) => (value <= 0.04045 ? value / 12.92 : ((value + 0.055) / 1.055) ** 2.4))
        .reduce((sum, value, index) => sum + value * [0.2126, 0.7152, 0.0722][index], 0)

    return elements.map((element) => {
      const ancestors: Element[] = []
      for (let current: Element | null = element; current; current = current.parentElement) {
        ancestors.unshift(current)
      }
      let background = [255, 255, 255]
      for (const ancestor of ancestors) {
        background = composite(channels(getComputedStyle(ancestor).backgroundColor), background)
      }
      const style = getComputedStyle(element)
      const foreground = composite(channels(style.color), background)
      const foregroundLuminance = luminance(foreground)
      const backgroundLuminance = luminance(background)
      return {
        text: element.textContent,
        color: style.color,
        background,
        contrast:
          (Math.max(foregroundLuminance, backgroundLuminance) + 0.05) /
          (Math.min(foregroundLuminance, backgroundLuminance) + 0.05),
      }
    })
  })
}

async function expectFullDescriptions(descriptions: Locator) {
  const measurements = await descriptions.evaluateAll((elements) =>
    elements.map((element) => ({
      text: element.textContent,
      width: element.getBoundingClientRect().width,
      clientWidth: element.clientWidth,
      scrollWidth: element.scrollWidth,
    }))
  )
  expect(measurements.length).toBeGreaterThan(10)
  for (const measurement of measurements) {
    expect(measurement.width, measurement.text ?? 'description width').toBeGreaterThan(0)
    expect(measurement.scrollWidth, measurement.text ?? 'complete description').toBeLessThanOrEqual(
      measurement.clientWidth + 1
    )
  }
  await descriptions.last().scrollIntoViewIfNeeded()
  await expect(descriptions.last()).toBeInViewport()
  return measurements
}

for (const theme of ['light', 'dark'] as const) {
  for (const width of [390, 768, 1440]) {
    test(
      'Learn code and shortcut reference remain readable at ' + width + 'px in ' + theme,
      async ({ page }, testInfo) => {
        await page.setViewportSize({ width, height: 844 })
        await page.addInitScript((value) => {
          localStorage.setItem('compileflow:theme', value)
          localStorage.setItem('compileflow:language', 'en')
        }, theme)
        await page.goto('/learn/examples/learn.tbbpm.greeting')
        await expect(
          page.getByRole('heading', { name: 'TBBPM Greeting', exact: true })
        ).toBeVisible()
        const codes = page.locator('[role="tabpanel"]:visible code:not(pre code)')
        await expect(codes.first()).not.toBeEmpty()
        const colors = await inlineCodeContrast(codes)
        expect(colors.length).toBeGreaterThan(0)
        for (const color of colors) {
          expect(color.contrast, color.text ?? 'inline code').toBeGreaterThanOrEqual(4.5)
        }

        await page.goto('/build/designer?modelType=tbbpm&source=new')
        const canvas = page.locator('.x6-graph')
        await expect(canvas).toBeVisible()
        await canvas.click({ position: { x: 50, y: 50 } })
        await page.keyboard.press('Control+/')
        const modal = page.getByRole('dialog', { name: 'Keyboard shortcuts', exact: true })
        await expect(modal).toBeVisible()
        // Opening focus can reset the list position if the test scrolls too early.
        await expect.poll(() => modal.evaluate((el) => el.matches(':focus-within'))).toBe(true)
        await modal.evaluate((element) =>
          Promise.all(
            element.getAnimations().map((animation) => animation.finished.catch(() => undefined))
          )
        )
        const descriptions = modal.locator(
          width === 390
            ? '.shortcuts-item-description'
            : '.ant-table-tbody tr.ant-table-row td:last-child'
        )
        await expect(descriptions.first()).toHaveText('Save flow')
        const measurements = await expectFullDescriptions(descriptions)
        const total = measurements.length
        const search = modal.getByRole('textbox', { name: 'Search shortcuts or actions…' })
        await search.fill('Redo')
        await expect(descriptions).toHaveText(['Redo'])
        await expect(modal.locator('kbd')).toHaveText(['Ctrl+Y', 'Ctrl+Shift+Z'])
        await search.fill('no-such-shortcut-audit')
        await expect(descriptions).toHaveCount(0)
        await search.fill('')
        await expect(descriptions).toHaveCount(total)

        const category = modal.getByRole('combobox', { name: 'Category', exact: true })
        await page.keyboard.press('Tab')
        await expect(category).toBeFocused()
        await page.keyboard.press('ArrowDown')
        await page.keyboard.press('Enter')
        await expect(descriptions).toHaveText(['Save flow'])
        await page.keyboard.press('Escape')
        await expect(category).toHaveAttribute('aria-expanded', 'false')
        await expect(modal).toBeVisible()

        if (width === 390) {
          await page.setViewportSize({ width: 768, height: 844 })
          await expect(modal.locator('.ant-table-tbody tr.ant-table-row td:last-child')).toHaveText(
            ['Save flow']
          )
          await expect(modal.locator('.shortcuts-list')).toHaveCount(0)
          await page.setViewportSize({ width: 390, height: 844 })
          await expect(descriptions).toHaveText(['Save flow'])
          await expect(modal.locator('.ant-table')).toHaveCount(0)
          await search.fill('Zoom')
          await expect(descriptions).toHaveCount(0)
          await search.fill('')
          await expect(descriptions).toHaveText(['Save flow'])
        }

        await testInfo.attach('readability-measurements', {
          body: JSON.stringify({ theme, width, colors, descriptions: measurements }, null, 2),
          contentType: 'application/json',
        })
        await page.keyboard.press('Escape')
        await expect(modal).not.toBeVisible()
      }
    )
  }
}

for (const theme of ['light', 'dark'] as const) {
  for (const width of [390, 1280]) {
    test(`Source viewer stays usable at ${width}px in ${theme}`, async ({
      page,
      context,
      browserName,
    }) => {
      await page.setViewportSize({ width, height: 900 })
      await page.addInitScript((value) => {
        localStorage.setItem('compileflow:theme', value)
        localStorage.setItem('compileflow:language', 'en')
      }, theme)
      if (browserName === 'chromium') {
        await context.grantPermissions(['clipboard-read', 'clipboard-write'])
      }

      await page.goto('/learn/examples/learn.bpmn.branch-selection')
      await page.getByRole('tab', { name: 'Code', exact: true }).click()
      const source = page.getByRole('region', {
        name: 'learn.bpmn.branch-selection.bpmn',
        exact: true,
      })
      const block = source.locator('..')
      const copy = block.getByRole('button', { name: 'Copy', exact: true })
      const download = block.getByRole('button', { name: 'Download', exact: true })
      await expect(source).toBeVisible()
      await expect(copy).toHaveText('Copy')
      await expect(download).toHaveText('Download')
      await expect(source).toHaveAttribute('tabindex', '0')

      const geometry = await block.evaluate((element) => {
        const bounds = element.getBoundingClientRect()
        return {
          documentWidth: document.documentElement.scrollWidth,
          left: bounds.left,
          right: bounds.right,
          buttons: Array.from(element.querySelectorAll('button'), (button) => {
            const rect = button.getBoundingClientRect()
            return { left: rect.left, right: rect.right, height: rect.height }
          }),
        }
      })
      expect(geometry.documentWidth).toBeLessThanOrEqual(width)
      expect(geometry.left).toBeGreaterThanOrEqual(0)
      expect(geometry.right).toBeLessThanOrEqual(width)
      for (const button of geometry.buttons) {
        expect(button.left).toBeGreaterThanOrEqual(geometry.left)
        expect(button.right).toBeLessThanOrEqual(geometry.right)
        expect(button.height).toBeGreaterThanOrEqual(width === 390 ? 44 : 30)
      }

      const gutters = await inlineCodeContrast(
        source.locator('.react-syntax-highlighter-line-number')
      )
      expect(gutters.length).toBeGreaterThan(0)
      for (const gutter of gutters) {
        expect(gutter.contrast).toBeGreaterThanOrEqual(4.5)
      }

      const downloadEvent = page.waitForEvent('download')
      await download.click()
      const file = await downloadEvent
      expect(file.suggestedFilename()).toBe('learn.bpmn.branch-selection.bpmn')
      const downloadedSource = await readFile(await file.path(), 'utf8')
      expect(downloadedSource).toContain('definitions')

      if (browserName === 'chromium') {
        await copy.click()
        await copy.click()
        await expect(page.getByText('Copied to clipboard', { exact: true })).toHaveCount(1)
        expect(await page.evaluate(() => navigator.clipboard.readText())).toBe(downloadedSource)

        await download.focus()
        await page.keyboard.press('Tab')
        await expect(source).toBeFocused()
      }
    })
  }
}
