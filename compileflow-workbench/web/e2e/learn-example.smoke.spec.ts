import { expect, test } from '@playwright/test'

const TIMEOUT = 15_000

test.describe('Learn example smoke', () => {
  test.beforeEach(async ({ page }) => {
    await page.addInitScript(() => localStorage.setItem('compileflow:language', 'zh'))
  })

  test('preserves concurrent completion from two open example tabs after refresh', async ({
    page,
    context,
  }) => {
    const firstId = 'learn.bpmn.branch-selection'
    const secondId = 'learn.tbbpm.parallel'
    await page.goto(`/learn/examples/${firstId}`)
    const other = await context.newPage()
    await other.goto(`/learn/examples/${secondId}`)
    const completionButton = /Mark as complete|标记为已完成/i
    await expect(page.getByRole('button', { name: completionButton })).toBeVisible()
    await expect(other.getByRole('button', { name: completionButton })).toBeVisible()
    await Promise.all([
      page.getByRole('button', { name: completionButton }).click(),
      other.getByRole('button', { name: completionButton }).click(),
    ])
    await expect(page.getByRole('button', { name: completionButton })).toHaveCount(0)
    await expect(other.getByRole('button', { name: completionButton })).toHaveCount(0)
    await expect(page.getByText(/^2 \/ \d+$/)).toBeVisible()
    await expect(other.getByText(/^2 \/ \d+$/)).toBeVisible()
    await page.reload()
    await expect(page.getByRole('button', { name: completionButton })).toHaveCount(0)
    await expect(page.getByText(/^2 \/ \d+$/)).toBeVisible()
    await other.reload()
    await expect(other.getByRole('button', { name: completionButton })).toHaveCount(0)
    await expect(other.getByText(/^2 \/ \d+$/)).toBeVisible()
    const stored = await page.evaluate(() =>
      Object.fromEntries(
        Object.entries(localStorage).filter(([key]) =>
          key.startsWith('compileflow:learning-progress')
        )
      )
    )
    expect(stored[`compileflow:learning-progress:completed:${firstId}`]).toBe('1')
    expect(stored[`compileflow:learning-progress:completed:${secondId}`]).toBe('1')
    expect(Object.keys(stored).sort()).toEqual(
      [
        `compileflow:learning-progress:completed:${firstId}`,
        `compileflow:learning-progress:completed:${secondId}`,
      ].sort()
    )
  })

  for (const action of ['click', 'Enter'] as const) {
    test(
      'returns to the trimmed global search after opening a result with ' + action,
      async ({ page }) => {
        await page.goto('/learn/examples')
        await page.getByRole('button', { name: /^打开全局搜索/ }).click()
        const dialog = page.getByRole('dialog')
        const query = dialog.getByRole('textbox', { name: '搜索示例和本地流程', exact: true })
        await query.fill('  问候  ')
        const result = dialog.getByRole('button', { name: /TBBPM 问候流程/ })
        await expect(result).toBeVisible()
        if (action === 'click') await result.click()
        else await query.press('Enter')

        await expect(page).toHaveURL('/learn/examples/learn.tbbpm.greeting')
        await expect(dialog).toHaveCount(0)
        await page.getByRole('button', { name: /返回示例列表$/ }).click()

        await expect(page).toHaveURL(/\/learn\/examples\?search=/)
        expect(new URL(page.url()).searchParams.get('search')).toBe('问候')
        await expect(page.getByRole('textbox', { name: '搜索示例…', exact: true })).toHaveValue(
          '问候'
        )
        await expect(page.locator('main article')).toHaveCount(1)
        await expect(
          page.locator('main article a[href="/learn/examples/learn.tbbpm.greeting"]')
        ).toBeVisible()
      }
    )
  }

  for (const width of [1280, 390]) {
    test('bookmarks can be revisited and removed at ' + width + 'px', async ({ page }) => {
      await page.setViewportSize({ width, height: 900 })
      const path = '/learn/examples/learn.bpmn.branch-selection'
      const favoriteKey = 'compileflow:feedback:favorite:learn.bpmn.branch-selection'
      await page.goto(path)
      const actions = page.getByRole('region', { name: '收藏与分享', exact: true })
      const bookmark = actions.getByRole('button', { name: '收藏', exact: true })
      const viewBookmarks = actions.getByRole('link', { name: '查看收藏', exact: true })
      await expect(bookmark).toHaveAttribute('aria-pressed', 'false')
      await expect(actions.getByRole('button', { name: '分享', exact: true })).toBeVisible()
      const feedback = page.getByRole('region', { name: '这个示例有帮助吗？', exact: true })
      await expect(feedback.getByRole('button', { name: '有帮助', exact: true })).toBeVisible()
      await expect(feedback.getByRole('button', { name: '没有帮助', exact: true })).toBeVisible()

      await bookmark.click()
      await expect(bookmark).toHaveAttribute('aria-pressed', 'true')
      expect(await page.evaluate((key) => localStorage.getItem(key), favoriteKey)).toBe('true')
      await expect(viewBookmarks).toHaveAttribute('href', '/learn/examples?bookmarked=1')
      await viewBookmarks.focus()
      await expect(viewBookmarks).toBeFocused()
      await viewBookmarks.press('Enter')

      await expect(page).toHaveURL('/learn/examples?bookmarked=1')
      const onlyBookmarks = page.getByRole('button', { name: /仅收藏$/ })
      const cards = page.locator('main article')
      const bookmarkedCard = cards.locator('a[href="' + path + '"]')
      await expect(onlyBookmarks).toHaveAttribute('aria-pressed', 'true')
      await expect(cards).toHaveCount(1)
      await expect(bookmarkedCard).toBeVisible()
      const search = page.getByRole('textbox', { name: '搜索示例…', exact: true })
      await search.fill('missing-bookmarked-example')
      await expect(cards).toHaveCount(0)
      await search.fill('')
      await expect(cards).toHaveCount(1)
      await expect
        .poll(() => page.evaluate(() => document.documentElement.scrollWidth))
        .toBeLessThanOrEqual(width)

      await page.reload()
      await expect(onlyBookmarks).toHaveAttribute('aria-pressed', 'true')
      await expect(cards).toHaveCount(1)
      await bookmarkedCard.click()
      await expect(page).toHaveURL(path)
      await expect(bookmark).toHaveAttribute('aria-pressed', 'true')
      await bookmark.click()
      await expect(bookmark).toHaveAttribute('aria-pressed', 'false')
      expect(await page.evaluate((key) => localStorage.getItem(key), favoriteKey)).not.toBe('true')
      await page.getByRole('button', { name: /返回示例列表$/ }).click()

      await expect(page).toHaveURL('/learn/examples?bookmarked=1')
      await expect(onlyBookmarks).toHaveAttribute('aria-pressed', 'true')
      await expect(cards).toHaveCount(0)
      await onlyBookmarks.click()
      await expect(onlyBookmarks).toHaveAttribute('aria-pressed', 'false')
      await expect(bookmarkedCard).toBeVisible()
      await expect(cards.locator('a[href="/learn/examples/learn.tbbpm.greeting"]')).toBeVisible()
      const voteKeys = await page.evaluate(() =>
        Object.keys(localStorage).filter((key) => key.startsWith('compileflow:feedback:vote:'))
      )
      expect(voteKeys).toEqual([])
    })
  }

  test('feedback survives a reload and stays independent of bookmarks', async ({ page }) => {
    await page.goto('/learn/examples/learn.bpmn.branch-selection')
    const helpful = page.getByRole('button', { name: '有帮助', exact: true })
    const unhelpful = page.getByRole('button', { name: '没有帮助', exact: true })
    const bookmark = page.getByRole('button', { name: '收藏', exact: true })
    await helpful.click()
    await bookmark.click()
    await page.reload()
    await expect(helpful).toHaveAttribute('aria-pressed', 'true')
    await unhelpful.click()
    await expect(helpful).toHaveAttribute('aria-pressed', 'false')
    await expect(unhelpful).toHaveAttribute('aria-pressed', 'true')
    await expect(bookmark).toHaveAttribute('aria-pressed', 'true')
  })

  test('keeps bookmarks synchronized across tabs, reloads, delayed events, and clear', async ({
    page,
    context,
  }) => {
    const path = '/learn/examples/learn.bpmn.branch-selection'
    const favoriteKey = 'compileflow:feedback:favorite:learn.bpmn.branch-selection'
    await page.goto(path)
    const bookmark = page
      .getByRole('region', { name: '收藏与分享', exact: true })
      .getByRole('button', { name: '收藏', exact: true })
    await expect(bookmark).toHaveAttribute('aria-pressed', 'false')

    const other = await context.newPage()
    await other.goto('/learn/examples?bookmarked=1')
    const otherCards = other.locator('main article')
    await expect(other.getByRole('button', { name: /仅收藏$/ })).toHaveAttribute(
      'aria-pressed',
      'true'
    )
    await expect(otherCards).toHaveCount(0)
    await bookmark.click()
    await expect(otherCards).toHaveCount(1)
    await otherCards.locator('a[href="' + path + '"]').click()
    const otherBookmark = other
      .getByRole('region', { name: '收藏与分享', exact: true })
      .getByRole('button', { name: '收藏', exact: true })
    await expect(otherBookmark).toHaveAttribute('aria-pressed', 'true')
    await page.reload()
    await expect(bookmark).toHaveAttribute('aria-pressed', 'true')

    await otherBookmark.click()
    await expect(bookmark).toHaveAttribute('aria-pressed', 'false')
    await bookmark.click()
    await expect(otherBookmark).toHaveAttribute('aria-pressed', 'true')
    await page.evaluate(async (key) => {
      window.dispatchEvent(
        new StorageEvent('storage', {
          key,
          newValue: 'false',
          storageArea: localStorage,
        })
      )
      await new Promise<void>((resolve) =>
        requestAnimationFrame(() => requestAnimationFrame(() => resolve()))
      )
    }, favoriteKey)
    expect(await page.evaluate((key) => localStorage.getItem(key), favoriteKey)).toBe('true')
    await expect(bookmark).toHaveAttribute('aria-pressed', 'true')

    await other.evaluate(() => {
      localStorage.clear()
      localStorage.setItem('compileflow:language', 'zh')
    })
    await expect(bookmark).toHaveAttribute('aria-pressed', 'false')
    await other.reload()
    await expect(otherBookmark).toHaveAttribute('aria-pressed', 'false')
    await other.getByRole('link', { name: '查看收藏', exact: true }).click()
    await expect(otherCards).toHaveCount(0)
    const feedbackKeys = await page.evaluate(() =>
      Object.keys(localStorage).filter((key) => key.startsWith('compileflow:feedback:'))
    )
    expect(feedbackKeys).toEqual([])
  })

  test('a failed bookmark write keeps the original selection and can be retried', async ({
    page,
  }) => {
    const errors: string[] = []
    page.on('pageerror', (error) => errors.push(error.message))
    const path = '/learn/examples/learn.bpmn.branch-selection'
    const favoriteKey = 'compileflow:feedback:favorite:learn.bpmn.branch-selection'
    await page.goto(path)
    const actions = page.getByRole('region', { name: '收藏与分享', exact: true })
    const bookmark = actions.getByRole('button', { name: '收藏', exact: true })
    await expect(bookmark).toHaveAttribute('aria-pressed', 'false')
    await page.evaluate(() => {
      const original = Storage.prototype.setItem
      Reflect.set(window, 'restoreBookmarkWrites', () => {
        Storage.prototype.setItem = original
      })
      Storage.prototype.setItem = function (key, value) {
        if (key.startsWith('compileflow:feedback:favorite:')) {
          throw new DOMException('Storage quota exceeded', 'QuotaExceededError')
        }
        original.call(this, key, value)
      }
    })

    await bookmark.click()
    await expect(page.getByText('收藏保存失败，请重试。', { exact: true })).toBeVisible()
    await expect(bookmark).toHaveAttribute('aria-pressed', 'false')
    await expect(page.getByText('已收藏', { exact: true })).toHaveCount(0)
    expect(await page.evaluate((key) => localStorage.getItem(key), favoriteKey)).toBeNull()

    await page.evaluate(() => {
      const restore = Reflect.get(window, 'restoreBookmarkWrites') as () => void
      restore()
      Reflect.deleteProperty(window, 'restoreBookmarkWrites')
    })
    await bookmark.click()
    await expect(bookmark).toHaveAttribute('aria-pressed', 'true')
    await expect(page.getByText('已收藏', { exact: true })).toBeVisible()
    expect(await page.evaluate((key) => localStorage.getItem(key), favoriteKey)).toBe('true')
    await actions.getByRole('link', { name: '查看收藏', exact: true }).click()
    await expect(page.locator('main article')).toHaveCount(1)
    await expect(page.locator('main article a[href="' + path + '"]')).toBeVisible()
    expect(errors).toEqual([])
  })

  test('unavailable bookmark reads retain an explicit unknown state until retry succeeds', async ({
    page,
  }) => {
    const errors: string[] = []
    page.on('pageerror', (error) => errors.push(error.message))
    await page.addInitScript(() => {
      localStorage.setItem('compileflow:feedback:favorite:learn.bpmn.branch-selection', 'true')
      const original = Storage.prototype.getItem
      Reflect.set(window, 'restoreBookmarkReads', () => {
        Storage.prototype.getItem = original
      })
      Storage.prototype.getItem = function (key) {
        if (key.startsWith('compileflow:feedback:favorite:')) {
          throw new DOMException('Storage access denied', 'SecurityError')
        }
        return original.call(this, key)
      }
    })
    await page.goto('/learn/examples/learn.bpmn.branch-selection')
    const actions = page.getByRole('region', { name: '收藏与分享', exact: true })
    const bookmark = actions.getByRole('button', { name: '收藏', exact: true })
    const unavailable = actions.getByRole('alert').filter({ hasText: '无法读取收藏' })
    await expect(unavailable).toBeVisible()
    await expect(bookmark).toBeDisabled()
    expect(await bookmark.getAttribute('aria-pressed')).toBeNull()
    await expect(actions.getByRole('button', { name: '分享', exact: true })).toBeEnabled()
    await expect(actions.getByRole('link', { name: '查看收藏', exact: true })).toHaveAttribute(
      'href',
      '/learn/examples?bookmarked=1'
    )

    await page.evaluate(() => {
      const restore = Reflect.get(window, 'restoreBookmarkReads') as () => void
      restore()
      Reflect.deleteProperty(window, 'restoreBookmarkReads')
    })
    await unavailable.getByRole('button', { name: /重\s*试$/ }).click()
    await expect(unavailable).toHaveCount(0)
    await expect(bookmark).toBeEnabled()
    await expect(bookmark).toHaveAttribute('aria-pressed', 'true')
    await actions.getByRole('link', { name: '查看收藏', exact: true }).click()
    await expect(page.locator('main article')).toHaveCount(1)
    await expect(
      page.locator('main article a[href="/learn/examples/learn.bpmn.branch-selection"]')
    ).toBeVisible()
    expect(errors).toEqual([])
  })

  test('renders the example source with syntax highlighting', async ({ page }) => {
    const pageErrors: Error[] = []
    const cspViolations: string[] = []
    page.on('pageerror', (error) => pageErrors.push(error))
    page.on('console', (message) => {
      if (message.type() === 'error' && message.text().includes('Content Security Policy')) {
        cspViolations.push(message.text())
      }
    })

    await page.goto('/learn/examples/learn.tbbpm.greeting')

    await expect(page.getByRole('heading', { name: /TBBPM (Greeting|问候流程)/ })).toBeVisible({
      timeout: TIMEOUT,
    })

    await page.getByRole('tab', { name: /Code|代码/ }).click()

    const source = page.locator('pre code.language-xml').first()
    await expect(source).toContainText('<bpm code="learn.tbbpm.greeting"')
    const hasHighlightedToken = await source.evaluate((codeElement) => {
      const inheritedColor = getComputedStyle(codeElement).color
      return Array.from(codeElement.querySelectorAll('span')).some(
        (token) => getComputedStyle(token).color !== inheritedColor
      )
    })
    expect(hasHighlightedToken).toBe(true)
    await expect(page.locator('body')).toHaveCSS('margin', '0px')
    expect(pageErrors).toEqual([])
    expect(cspViolations).toEqual([])
  })
})
