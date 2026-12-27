import { expect, test, type Page } from '@playwright/test'

async function connectNamedNodes(page: Page) {
  await page.getByRole('button', { name: '连接节点（也可用键盘）' }).click()
  const dialog = page.getByRole('dialog', { name: '创建连接' })
  for (const [index, name] of ['业务入口', '业务完成'].entries()) {
    const input = dialog.getByRole('combobox').nth(index)
    await input.click()
    await input.fill(name)
    await page
      .locator('.ant-select-dropdown:visible .ant-select-item-option-content')
      .filter({ hasText: name })
      .click()
    await expect(page.locator('.ant-select-dropdown:visible')).toHaveCount(0)
  }
  await dialog.getByRole('button', { name: /创\s*建/ }).click()
  await expect(dialog).toBeHidden()
}

for (const model of ['tbbpm', 'bpmn'] as const) {
  test(`${model} named connections and debugger actions remain readable in compact panels`, async ({
    page,
  }) => {
    await page.setViewportSize({ width: 1440, height: 900 })
    await page.addInitScript(() => {
      localStorage.setItem('compileflow:language', 'zh')
    })
    const blockedWrites: string[] = []
    await page.route('**/api/**', async (route) => {
      if (route.request().method() === 'GET') {
        await route.continue()
      } else {
        blockedWrites.push(route.request().method() + ' ' + new URL(route.request().url()).pathname)
        await route.abort()
      }
    })
    await page.goto(`/build/designer?source=new&modelType=${model}`)
    await expect(page.locator('.x6-graph')).toBeVisible()
    for (const [word, name] of [
      ['开始', '业务入口'],
      ['结束', '业务完成'],
    ]) {
      await page.locator('.drag-palette-item').filter({ hasText: word }).first().click()
      const input = page.getByRole('textbox', { name: '节点名称', exact: true })
      await input.fill(name)
      await input.press('Tab')
    }
    await connectNamedNodes(page)
    const info = page.locator('.edge-info-block')
    await expect(info.locator(':scope > div').nth(0)).toContainText('业务入口')
    await expect(info.locator(':scope > div').nth(1)).toContainText('业务完成')
    await expect(info.locator('code')).toHaveCount(2)
    await expect(info.locator('code').nth(0)).not.toBeEmpty()
    await expect(info.locator('code').nth(1)).not.toBeEmpty()

    await page.getByRole('button', { name: '调试流程', exact: true }).click()
    const panel = page.locator('.flow-debugger-panel')
    const title = panel.locator('.debugger-card-title')
    const actions = panel.locator('.debugger-action-bar')
    await expect(actions).toBeVisible()
    await actions.getByRole('button', { name: /开始$/ }).click()
    await expect(title.getByText('已完成', { exact: true })).toBeVisible()

    for (const width of [1440, 768, 390]) {
      await page.setViewportSize({ width, height: 900 })
      const expand = page.getByRole('button', { name: '展开属性面板', exact: true })
      if (await expand.isVisible()) await expand.click()
      for (const [mode, label, count] of [
        ['浏览器模拟', '初始变量（JSON）', 4],
        ['服务器执行', '输入参数（JSON）', 3],
      ] as const) {
        await panel.locator('.ant-segmented-item-label').filter({ hasText: mode }).click()
        await expect(title).toBeInViewport()
        await expect(panel.getByRole('textbox', { name: label, exact: true })).toBeVisible()
        await expect(actions.locator('button')).toHaveCount(count)
        await expect
          .poll(() =>
            title.evaluate((element) => {
              const card = element.closest('.ant-card')!
              const bounds = card.getBoundingClientRect()
              const header = card.querySelector('.ant-card-head-title')!
              const buttons = [...card.querySelectorAll('.debugger-action-bar button')]
              return (
                header.clientWidth > 100 &&
                header.scrollWidth <= header.clientWidth + 2 &&
                buttons.every((button) => {
                  const rect = button.getBoundingClientRect()
                  return rect.width > 0 && rect.x >= bounds.x - 1 && rect.right <= bounds.right + 1
                })
              )
            })
          )
          .toBe(true)
      }
    }
    expect(blockedWrites).toEqual([])
  })
}
