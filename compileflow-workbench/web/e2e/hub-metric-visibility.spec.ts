import { expect, test } from '@playwright/test'

test('workspace summary numbers remain legible on their stage in both themes', async ({ page }) => {
  const surfaces = [
    { route: '/build', selector: '[class*="workspaceSignalHead"] > strong', count: 1 },
    { route: '/operate', selector: '[class*="signalMetrics"] strong', count: 4 },
  ]
  for (const theme of ['light', 'dark'] as const) {
    for (const { route, selector, count } of surfaces) {
      await page.goto(route)
      await expect(page.getByRole('heading', { level: 1 })).toBeVisible()
      if ((await page.locator('html').getAttribute('data-theme')) !== theme) {
        await page
          .getByRole('button', { name: /切换到.*色模式|Switch to (?:dark|light) mode/i })
          .click()
      }
      await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
      const values = page.locator(selector)
      await expect(values).toHaveCount(count)
      await expect(values.first()).toBeVisible()
      const contrasts = await values.evaluateAll((elements) => {
        const channels = (value: string) => (value.match(/[\d.]+/g) ?? []).map(Number)
        const luminance = (rgb: number[]) =>
          rgb.slice(0, 3).reduce((sum, channel, index) => {
            const value = channel / 255
            const linear = value <= 0.04045 ? value / 12.92 : ((value + 0.055) / 1.055) ** 2.4
            return sum + linear * [0.2126, 0.7152, 0.0722][index]
          }, 0)
        return elements.map((element) => {
          const stage = element.closest('section')
          if (!stage) throw new Error('The summary has no containing stage')
          // A themed panel may be solid. Use the nearest opaque layer behind the value.
          let surface: Element = element
          while (
            surface !== stage &&
            getComputedStyle(surface).backgroundColor === 'rgba(0, 0, 0, 0)'
          ) {
            surface = surface.parentElement!
          }
          const style = getComputedStyle(surface)
          const colors = [
            style.backgroundColor,
            ...(style.backgroundImage.match(/rgba?\([^)]+\)/g) ?? []),
          ].map(channels)
          const opaque = colors.filter((color) => color.length === 3 || color[3] === 1)
          if (!opaque.length) throw new Error('The stage has no opaque background')
          let backgrounds = opaque.map((color) => color.slice(0, 3))
          for (const overlay of colors.filter((color) => color.length === 4 && color[3] < 1)) {
            backgrounds = backgrounds.concat(
              backgrounds.map((background) =>
                background.map(
                  (value, index) => overlay[index] * overlay[3] + value * (1 - overlay[3])
                )
              )
            )
          }
          const foreground = luminance(channels(getComputedStyle(element).color))
          return Math.min(
            ...backgrounds.map((background) => {
              const value = luminance(background)
              return (Math.max(foreground, value) + 0.05) / (Math.min(foreground, value) + 0.05)
            })
          )
        })
      })
      for (const contrast of contrasts) expect(contrast).toBeGreaterThanOrEqual(4.5)
    }
  }
})
