import { expect, test as base, type Page } from '@playwright/test'

const test = base.extend({
  page: async ({ page }, use) => {
    const errors: string[] = []
    page.on('pageerror', (error) => errors.push(error.message))
    page.on('response', (response) => {
      if (response.status() >= 400) errors.push(response.status() + ' ' + response.url())
    })
    page.on('request', (request) => {
      const { pathname } = new URL(request.url())
      if (/^\/(?:workbench\/)?(?:api|health|actuator)(?:\/|$)/.test(pathname) || request.method() !== 'GET') {
        errors.push(request.method() + ' ' + request.url())
      }
    })
    await use(page)
    expect(errors).toEqual([])
  },
})

test('website, localized documentation, and standalone Workbench share the same static origin', async ({
  page,
}) => {
  for (const path of ['/', '/zh/']) {
    await page.goto(path)
    await page.getByRole('link', { name: path === '/' ? 'Quick start' : '快速开始', exact: true }).click()
    await expect(page).toHaveURL(path + 'docs/quick-start/')
    await expect(page.locator('h1')).toBeVisible()
  }
  await page.goto('/zh/')
  await page.getByRole('banner').getByRole('link', { name: '示例', exact: true }).click()
  await expect(page).toHaveURL('/workbench/#/learn/examples')
  await expect(page.getByRole('heading', { name: '示例库' })).toBeVisible()
  await page.reload()
  await expect(page.getByRole('heading', { name: '示例库' })).toBeVisible()
})

async function expectPaintedTitle(page: Page, title: string) {
  const heading = page.getByRole('heading', { level: 1 })
  await expect(heading).toHaveText(title)
  // WebKit can lay out transparent text without painting the gradient if it
  // is on an ancestor of the positioned title. Check pixels above the underline.
  const pixels = await heading.screenshot({ animations: 'disabled' })
  const contrast = await page.evaluate(async bytes => {
    const image = await createImageBitmap(new Blob([new Uint8Array(bytes)], { type: 'image/png' }))
    const canvas = document.createElement('canvas')
    canvas.width = 96
    canvas.height = 24
    const ctx = canvas.getContext('2d')!
    ctx.drawImage(image, 0, 0, image.width, image.height * 0.75, 0, 0, 96, 24)
    const red = ctx.getImageData(0, 0, 96, 24).data.filter((_, i) => i % 4 === 0)
    return Math.max(...red) - Math.min(...red)
  }, Array.from(pixels))
  expect(contrast).toBeGreaterThan(80)
}

async function openWorkbench(page: Page, lang: 'en' | 'zh') {
  const link = page.getByRole('banner').getByRole('link', {
    name: lang === 'zh' ? '打开工作台' : 'Open Workbench',
    exact: true,
  })
  await expect(link).toHaveAttribute('href', '/workbench/?lang=' + lang)
  await link.click()
  await expect(page).toHaveURL('/workbench/#/build')
  await expect(page.locator('html')).toHaveAttribute('data-compileflow-site', 'true')
  await expect(page.locator('html')).toHaveAttribute('lang', lang === 'zh' ? 'zh-CN' : 'en')
  await expect(page.getByTestId('home-showcase')).toHaveCount(0)
}

function draftId(url: string) {
  const { hash } = new URL(url)
  const query = new URLSearchParams(hash.split('?')[1])
  expect(hash).toMatch(/^#\/build\/designer\?/)
  expect(query.get('source')).toBe('workspaceProcess')
  expect(query.has('nodeId')).toBe(false)
  expect(query.get('processId')).toBeTruthy()
  return query.get('processId')
}

for (const { lang, id, name, example } of [
  { lang: 'en', id: 'left', name: 'Left calculation', example: 'learn.tbbpm.parallel' },
  { lang: 'zh', id: 'decision', name: 'Amount decision', example: 'learn.bpmn.branch-selection' },
] as const) {
  const zh = lang === 'zh'
  const home = zh ? '/zh/' : '/'
  const title = zh ? '流程随业务而变' : 'Workflows that evolve with your business'
  const editExample = zh ? /编辑示例/ : /Edit example/

  test(`${lang} opens the workspace directly and offers the first example`, async ({ page }) => {
    await page.goto(home)
    await expectPaintedTitle(page, title)
    await expect(page.getByRole('banner').getByRole('link', { name: zh ? '运维沙盒' : 'Operations sandbox' }))
      .toHaveAttribute('href', '/workbench/?lang=' + lang + '#/operate')
    await expect(page.locator('html')).toHaveAttribute('lang', zh ? 'zh-CN' : 'en')
    await expect(page.getByRole('main')).toContainText(zh ? '模拟数据' : 'simulated data')
    await openWorkbench(page, lang)
    await page.getByRole('button', { name: editExample }).click()
    await expect(page.locator('.x6-node[data-cell-id="left"]')).toBeVisible()
    await expect(page.locator('.x6-node-selected')).toHaveCount(0)
  })

  test(`${lang} opens ${name} in the designer and resumes exactly one saved draft`, async ({ page }) => {
    await page.setViewportSize({ width: 1440, height: 900 })
    await page.goto(home)
    if (example.startsWith('learn.bpmn.'))
      await page.getByRole('button', { name: 'BPMN', exact: true }).click()
    await expect(page.getByRole('link', { name: editExample })).toHaveAttribute('href', /source=example/)
    await expect(page.getByRole('link', { name: zh ? '查看示例' : 'View example' })).toHaveJSProperty(
      'href',
      new URL('/workbench/?lang=' + lang + '#/learn/examples/' + example, page.url()).href
    )
    const node = page.getByRole('button', { name, exact: true })
    if (zh) await node.press('Enter')
    else await node.click()
    await expect(node).toHaveAttribute('aria-pressed', 'true')
    await expect(page.getByRole('status')).toContainText(name)
    await page.getByRole('button', { name: 'XML', exact: true }).click()
    const source = page.locator('pre:visible')
    await expect(source).toContainText(example)
    await expect(source.locator('mark')).toContainText('id="' + id + '"')
    await page.getByRole('button', { name: zh ? '流程图' : 'Diagram', exact: true }).click()
    await expect(node).toHaveAttribute('aria-pressed', 'true')
    await page.getByRole('link', { name: zh ? '编辑此节点' : 'Edit this node', exact: true }).click()

    const selected = page.locator('.x6-node-selected')
    const field = page.getByRole('textbox', { name: zh ? '节点名称' : 'Node name', exact: true })
    await expect(selected).toHaveAttribute('data-cell-id', id)
    await expect(selected).toBeInViewport()
    await expect(field).toHaveValue(name)
    const savedId = draftId(page.url())
    const renamed = name + ' revised'
    await field.fill(renamed)
    await field.press('ControlOrMeta+S')
    await expect(page.locator('.header-save-btn')).toHaveText(zh ? '已保存' : 'Saved')
    await page.reload()
    const savedNode = page.locator(`.x6-node[data-cell-id="${id}"]`)
    await expect(savedNode).toBeVisible()
    await expect(selected).toHaveCount(0)
    expect(draftId(page.url())).toBe(savedId)

    await page.goto(home)
    await openWorkbench(page, lang)
    await expect(page.getByRole('button', { name: zh ? /^所有流程\s*1$/ : /^All flows\s*1$/ })).toBeVisible()
    await page.getByRole('button', { name: zh ? /继续编辑/ : /Resume editing/ }).click()
    await savedNode.click()
    expect(draftId(page.url())).toBe(savedId)
    await expect(field).toHaveValue(renamed)
  })

  test(`${lang} mobile showcase switches diagrams and XML without horizontal overflow`, async ({ page }) => {
    for (const width of [320, 390]) {
      await page.setViewportSize({ width, height: 844 })
      await page.goto(home)
      await expectPaintedTitle(page, title)
      await page.evaluate(() => document.fonts.ready.then(() => undefined))
      const fits = () =>
        expect
          .poll(() => page.evaluate(() => document.documentElement.scrollWidth))
          .toBeLessThanOrEqual(width)
      const menu = page.getByRole('button', { name: zh ? '导航菜单' : 'Navigation menu' })
      await menu.click()
      await expect(page.getByRole('navigation')).toBeVisible()
      await fits()
      await page.keyboard.press('Escape')
      await expect(page.getByRole('navigation')).toBeHidden()
      await expect(menu).toBeFocused()
      await expect(page.getByRole('button', { name: 'Right calculation' })).toBeVisible()
      await fits()
      await page.getByRole('button', { name: 'BPMN', exact: true }).click()
      await expect(page.getByRole('button', { name: 'Amount decision' })).toBeVisible()
      await fits()
      await page.getByRole('button', { name: 'XML', exact: true }).click()
      await expect(page.locator('pre:visible')).toContainText('exclusiveGateway')
      await fits()
      await page.getByRole('button', { name: 'TBBPM', exact: true }).click()
      await expect(page.locator('pre:visible')).toContainText('learn.tbbpm.parallel')
      await fits()
    }
  })

  test(`${lang} links directly to the payment rollout and pending AI approval`, async ({ page }) => {
    await page.goto(home)
    await page.getByRole('link', { name: zh ? /支付流程灰度发布/ : /Payment rollout/ }).click()
    await expect(page).toHaveURL('/workbench/#/operate/deployments/deploy-002')
    await expect(page.getByRole('main')).toContainText('payment-process-tbbpm')
    await page.getByRole('button', { name: zh ? /健康评估/ : /Evaluate health/ }).click()
    await expect(page.getByText(zh ? '灰度版本健康' : 'Canary is healthy', { exact: true })).toBeVisible()

    await page.goto(home)
    await page.getByRole('link', { name: zh ? /AI 简报跨日审批/ : /AI brief approval/ }).click()
    await expect(page).toHaveURL(
      '/workbench/#/operate/durable-runs?runId=10000000-0000-4000-8000-000000000001'
    )
    await expect(page.getByRole('main')).toContainText('research.approved')
    const approve = page.getByRole('button', { name: zh ? /模拟回调/ : /Simulate callback/ })
    await approve.click()
    await expect(page.getByRole('main')).toContainText('BRIEF-000001')
    await expect(approve).toHaveCount(0)
  })
}

test('search returns results in the active documentation language', async ({ page }) => {
  for (const { path, button, query, resultPath } of [
    { path: '/docs/quick-start/', button: 'Search', query: 'durable', resultPath: /^\/docs\// },
    { path: '/zh/docs/quick-start/', button: '搜索', query: '持久化', resultPath: /^\/zh\/docs\// },
  ]) {
    await page.goto(path)
    await page.getByRole('button', { name: button, exact: true }).click()
    await page.locator('.pagefind-ui__search-input').fill(query)
    await expect(page.locator('.pagefind-ui__result-link').first()).toHaveAttribute('href', resultPath)
  }
})

test('the site opens the sandbox and keeps Learn examples and documentation accessible', async ({ page }) => {
  await page.goto('/')
  await expect(page.locator('[data-element-id]:visible')).toHaveCount(6)
  await page.getByRole('link', { name: 'Operations sandbox' }).click()
  await expect(page).toHaveURL(/#\/operate$/)
  await expect(page.getByRole('heading', { name: 'Guided scenarios' })).toBeVisible()
  await expect(page.getByRole('link', { name: 'Durable runs', exact: true })).toBeVisible()
  await page.getByRole('banner').getByRole('link', { name: 'Learn', exact: true }).click()
  await expect(page.getByRole('heading', { name: 'Start with a workflow' })).toBeVisible()
  await expect(page.getByRole('heading', { name: 'Examples and tools' })).toBeVisible()
  await expect(page.getByRole('main')).not.toContainText(/QLExpress/i)
  await expect(page.getByText('Input / output mapping', { exact: true })).toBeVisible()
  const preview = page.locator('[data-flow-preview="ready"]')
  await expect(preview).toBeVisible()
  await expect(preview.locator('[data-element-id]')).toHaveCount(3)
  await expect(preview.locator('svg > path[marker-end]')).toHaveCount(2)
  await expect(page.getByRole('button', { name: /Edit greeting flow/ })).toBeVisible()
  await page.getByRole('button', { name: 'App menu' }).click()
  await expect(page.getByRole('link', { name: 'Docs', exact: true })).toHaveAttribute(
    'href',
    'https://compileflow.github.io/docs/'
  )
})

test('every direct documentation entry identifies the published revision', async ({ page }) => {
  const response = await page.request.get('/release.json')
  const { version, channel } = await response.json()
  for (const path of ['/docs/', '/zh/docs/', '/docs/quick-start/', '/zh/docs/quick-start/']) {
    await page.goto(path)
    await expect(page.locator('.sl-banner')).toContainText(version)
    if (channel === 'preview') await expect(page.locator('.sl-banner')).toContainText(/preview|开发预览/i)
    await expect(page.locator('meta[name="description"]')).toHaveAttribute('content', /.+/)
  }
})

test('Learn documentation links lead to the localized published documentation', async ({ page }) => {
  await page.goto('/workbench/')
  await expect(page).toHaveURL('/workbench/#/build')
  await page.goto('/workbench/#/learn/examples/learn.bpmn.branch-selection')
  await page.getByRole('tab', { name: 'Docs' }).click()
  const link = page.getByRole('link', { name: 'BPMN format guide' })
  await expect(link).toHaveAttribute(
    'href',
    'https://compileflow.github.io/docs/specifications/process-formats/'
  )
  await page.getByRole('button', { name: 'Switch to Chinese' }).click()
  await expect(page.locator('html')).toHaveAttribute('lang', 'zh-CN')
  await page.reload()
  await page.getByRole('tab', { name: '说明' }).click()
  await expect(page.getByRole('link', { name: 'BPMN 流程格式' })).toHaveAttribute(
    'href',
    'https://compileflow.github.io/zh/docs/specifications/process-formats/'
  )
})
