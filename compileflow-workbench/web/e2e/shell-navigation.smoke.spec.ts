import { expect, test } from '@playwright/test'

test('a Learn action focused on mount is visible from its first frame', async ({ page }) => {
  await page.addInitScript(() => {
    const observer = new MutationObserver(() => {
      const action = document.querySelector<HTMLButtonElement>('main [data-hub-surface] button')
      if (!action) return
      observer.disconnect()
      action.focus()
      const visible = action.checkVisibility({ opacityProperty: true, visibilityProperty: true })
      action.dataset.visibleAtFocus = String(document.activeElement === action && visible)
    })
    observer.observe(document, { childList: true, subtree: true })
  })
  await page.goto('/learn')
  await expect(page.locator('main [data-hub-surface] button').first()).toHaveAttribute(
    'data-visible-at-focus',
    'true'
  )
})

for (const language of ['zh', 'en'] as const) {
  test(`header controls remain reachable at responsive boundaries in ${language}`, async ({
    page,
  }) => {
    await page.addInitScript(
      (value) => localStorage.setItem('compileflow:language', value),
      language
    )
    await page.goto('/learn')
    const header = page.getByRole('banner')
    // The runtime label and typeface both affect the width available to the menu.
    await expect(header.locator('[data-runtime]:not([data-runtime="unknown"])')).toBeVisible()
    await page.evaluate(() => document.fonts.ready.then(() => undefined))

    for (const width of [
      320, 390, 767, 768, 800, 860, 861, 900, 960, 1023, 1024, 1025, 1100, 1199, 1200, 1440,
    ]) {
      await page.setViewportSize({ width, height: 900 })
      await expect
        .poll(
          () =>
            header.evaluate((element) => {
              const failures: string[] = []
              if (document.documentElement.scrollWidth > window.innerWidth + 1) {
                failures.push('page overflow')
              }
              for (const control of element.querySelectorAll<HTMLElement>(
                'a, button, .ant-menu-submenu-title'
              )) {
                if (!control.checkVisibility({ opacityProperty: true, visibilityProperty: true })) {
                  continue
                }
                const rect = control.getBoundingClientRect()
                if (rect.width === 0 || rect.height === 0) continue
                const hit = document.elementFromPoint(
                  rect.left + rect.width / 2,
                  rect.top + rect.height / 2
                )
                if (!hit || !control.contains(hit)) {
                  failures.push(
                    control.getAttribute('aria-label') || control.textContent || 'control'
                  )
                }
              }
              return failures
            }),
          { message: `Every visible header action must be clickable at ${width}px` }
        )
        .toEqual([])
    }

    await page.setViewportSize({ width: 768, height: 900 })
    // Wait for the resized menu to finish moving links into or out of the overflow
    // before traversing its focus order.
    await header.getByRole('navigation').evaluate(async (menu) => {
      let previous = ''
      let stableFrames = 0
      while (stableFrames < 3) {
        await new Promise<void>((resolve) => requestAnimationFrame(() => resolve()))
        const layout = Array.from(menu.children, (item) => {
          const rect = item.getBoundingClientRect()
          return [rect.x, rect.width, item.getAttribute('aria-hidden')].join(':')
        }).join(',')
        stableFrames = layout === previous ? stableFrames + 1 : 0
        previous = layout
      }
    })
    await header.locator('a[href="/"][aria-label]').focus()
    for (let step = 0; step < 16; step += 1) {
      await page.keyboard.press('Tab')
      expect(
        await page.evaluate(() => {
          const active = document.activeElement
          return (
            active === document.body ||
            // The greeting diagram follows the header in the tab order.
            ((active instanceof HTMLElement ||
              (active instanceof SVGGElement &&
                active.matches('[role="button"][data-element-id]'))) &&
              !active.closest('[aria-hidden="true"]') &&
              active.checkVisibility({ opacityProperty: true, visibilityProperty: true }))
          )
        })
      ).toBe(true)
    }
    const operate = header.getByRole('link', {
      name: language === 'en' ? 'Operate' : '运维',
      exact: true,
    })
    if (!(await operate.isVisible())) {
      await header.locator('.ant-menu-overflow-item-rest .ant-menu-submenu-title').hover()
    }
    await page
      .getByRole('link', {
        name: language === 'en' ? 'Operate' : '运维',
        exact: true,
      })
      .click()
    await expect(page).toHaveURL(/\/operate$/)
  })
}

test('mobile section navigation contains focus, closes with Escape and returns focus', async ({
  page,
}) => {
  await page.addInitScript(() => localStorage.setItem('compileflow:language', 'en'))
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/learn/examples')

  const trigger = page.getByRole('button', { name: 'Open section navigation', exact: true })
  await trigger.press('Enter')
  const drawer = page.getByRole('dialog', { name: 'Learn', exact: true })
  await expect(drawer).toBeVisible()
  await expect(drawer).toHaveAttribute('aria-modal', 'true')
  await expect(trigger).toHaveAttribute('aria-expanded', 'true')

  const backgroundFilter = page.getByRole('combobox', { name: 'Difficulty', exact: true })
  await backgroundFilter.focus()
  await expect(backgroundFilter).not.toBeFocused()
  for (const key of ['Tab', 'Tab', 'Tab', 'Tab', 'Shift+Tab', 'Shift+Tab']) {
    await page.keyboard.press(key)
    await expect
      .poll(() =>
        drawer.evaluate((element) => {
          const active = document.activeElement
          return active === document.body || element.closest('.ant-drawer')?.contains(active)
        })
      )
      .toBe(true)
  }

  await drawer.getByRole('button', { name: 'Close section navigation', exact: true }).focus()
  await page.keyboard.press('Escape')
  await expect(drawer).toBeHidden()
  await expect(trigger).toBeFocused()
  await expect(trigger).toHaveAttribute('aria-expanded', 'false')

  await trigger.press('Enter')
  await expect(drawer).toBeVisible()
  await drawer.getByRole('link', { name: 'Tutorials', exact: true }).click()
  await expect(drawer).toBeHidden()
  await expect(trigger).toBeFocused()

  await trigger.press('Enter')
  await expect(drawer).toBeVisible()
  await page.setViewportSize({ width: 1280, height: 900 })
  await expect(drawer).toBeHidden()
  await expect(trigger).toHaveCount(0)
  await backgroundFilter.focus()
  await expect(backgroundFilter).toBeFocused()
})
