import { expect, type Locator, type Page, test } from '@playwright/test'

import { assertNoPageErrors, exportDesignerXml, trackErrors } from './journey-helpers'
import { expectTaskScriptSource, replaceMonacoText } from './monaco-test-helpers'

type Model = 'tbbpm' | 'bpmn'

const SECOND_SOURCE = 'String marker = "second node";\nreturn marker;'
const LONG_SOURCE = [
  'String marker = "customer <receipt> & settlement";',
  'int total = 0;',
  ...Array.from({ length: 40 }, (_, index) => `total += ${index}; // calculation ${index}`),
  'return marker + total;',
].join('\n')

function fixture(model: Model): string {
  if (model === 'tbbpm') {
    return `<bpm code="script.history" name="Script history">
      <start id="start"><transition to="first"/></start>
      <scriptTask id="first" name="First script">
        <action type="script" language="java"><code>return "initial";</code></action>
        <transition to="second"/>
      </scriptTask>
      <scriptTask id="second" name="Second script">
        <action type="script" language="java"><code>${SECOND_SOURCE}</code></action>
        <transition to="end"/>
      </scriptTask>
      <end id="end"/>
    </bpm>`
  }
  return `<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
      xmlns:cf="http://www.compileflow.org" targetNamespace="urn:script-history">
    <bpmn:process id="script.history" name="Script history" isExecutable="true">
      <bpmn:startEvent id="start"/>
      <bpmn:scriptTask id="first" name="First script" scriptFormat="java">
        <bpmn:script>return "initial";</bpmn:script>
      </bpmn:scriptTask>
      <bpmn:scriptTask id="second" name="Second script" scriptFormat="java">
        <bpmn:script>${SECOND_SOURCE}</bpmn:script>
      </bpmn:scriptTask>
      <bpmn:endEvent id="end"/>
      <bpmn:sequenceFlow id="enter" sourceRef="start" targetRef="first"/>
      <bpmn:sequenceFlow id="next" sourceRef="first" targetRef="second"/>
      <bpmn:sequenceFlow id="leave" sourceRef="second" targetRef="end"/>
    </bpmn:process>
  </bpmn:definitions>`
}

async function openFixture(page: Page, model: Model) {
  await page.addInitScript(() => localStorage.setItem('compileflow:language', 'zh'))
  await page.goto(`/build/designer?modelType=${model}&source=new`)
  await page.waitForURL(
    (url) =>
      url.searchParams.get('source') === 'workspaceProcess' && url.searchParams.has('processId')
  )
  await expect(page.locator('.x6-graph')).toBeVisible({ timeout: 25_000 })
  const [chooser] = await Promise.all([
    page.waitForEvent('filechooser'),
    (async () => {
      await page.locator('.header-more-btn').click()
      await page.getByText('导入 XML', { exact: true }).click()
    })(),
  ])
  await chooser.setFiles({
    name: `history.${model === 'tbbpm' ? 'bpm' : 'bpmn'}`,
    mimeType: 'application/xml',
    buffer: Buffer.from(fixture(model)),
  })
  await expect(page.locator('.ant-message-notice').filter({ hasText: 'XML 已导入' })).toBeVisible()
}

async function selectScript(page: Page, model: Model, id: string): Promise<Locator> {
  await page.getByRole('button', { name: '搜索节点（Ctrl+F）' }).click()
  const dialog = page.getByRole('dialog').filter({ hasText: '搜索节点' })
  await dialog.getByRole('searchbox', { name: '搜索节点' }).fill(id)
  await dialog
    .locator('.node-search-result-item')
    .filter({
      has: page.locator('.node-search-meta-code').filter({ hasText: new RegExp(`^${id}$`) }),
    })
    .click()
  await expect(dialog).toBeHidden()
  const editor = page.locator(`.${model}-designer-right-sider .monaco-editor`).first()
  await expect(editor).toBeVisible({ timeout: 25_000 })
  return editor
}

async function readRawSource(editor: Locator): Promise<string> {
  return editor.evaluate((element) => {
    const { monaco } = globalThis as typeof globalThis & {
      monaco?: {
        editor: {
          getEditors(): readonly {
            getDomNode(): HTMLElement | null
            getValue(): string
          }[]
        }
      }
    }
    const instance = monaco?.editor.getEditors().find((entry) => entry.getDomNode() === element)
    if (!instance) throw new Error('The mounted script editor is unavailable')
    return instance.getValue()
  })
}

async function readSource(editor: Locator): Promise<string> {
  return (await readRawSource(editor)).replace(/\r\n/g, '\n')
}

async function endTextEdit(page: Page) {
  await page.keyboard.press('ArrowLeft')
  await page.keyboard.press('ArrowRight')
}

async function expectFocused(editor: Locator) {
  await expect
    .poll(() => editor.evaluate((element) => element.contains(document.activeElement)))
    .toBe(true)
}

async function saveFromEditor(page: Page, editor: Locator, modifier: string) {
  await editor.click()
  await page.keyboard.press(`${modifier}+S`)
  await expect(page.getByRole('button', { name: '已保存', exact: true })).toBeVisible()
  await expectFocused(editor)
}

async function verifyHistoryBoundary(
  page: Page,
  editor: Locator,
  previous: string,
  modifier: string
) {
  const next = `${previous}\n// revised through the script editor`
  await replaceMonacoText(editor, next)
  await endTextEdit(page)
  const undo = page.getByRole('button', { name: /^撤销/ })
  const redo = page.getByRole('button', { name: /^重做/ })
  await undo.click()
  await expect.poll(() => readSource(editor)).toBe(previous)
  await editor.click()
  await page.keyboard.press(`${modifier}+Z`)
  await expect.poll(() => readSource(editor)).toBe(previous)
  await expect(redo).toBeEnabled()
  await redo.click()
  await expect.poll(() => readSource(editor)).toBe(next)
  await editor.click()
  await page.keyboard.press(`${modifier}+Z`)
  await expect.poll(() => readSource(editor)).toBe(next)
  await undo.click()
  await expect.poll(() => readSource(editor)).toBe(previous)
  await redo.click()
  await expect.poll(() => readSource(editor)).toBe(next)
  const resumed = `${next}\n// continued after history navigation`
  await replaceMonacoText(editor, resumed)
  await endTextEdit(page)
  await page.keyboard.press(`${modifier}+Z`)
  await expect.poll(() => readSource(editor)).toBe(next)
  await page.keyboard.press(`${modifier}+Shift+Z`)
  await expect.poll(() => readSource(editor)).toBe(resumed)
  return resumed
}

test.use({ viewport: { width: 1440, height: 1000 } })

test('the expanded script editor remains reachable on a narrow screen', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await page.addInitScript(() => {
    localStorage.setItem('compileflow:language', 'zh')
    localStorage.setItem('compileflow:theme', 'dark')
  })
  await page.goto('/build/designer?modelType=tbbpm&source=template&templateId=tpl-2')
  await page.waitForURL((url) => url.searchParams.get('source') === 'workspaceProcess')
  await page.locator('.tbbpm-node-scripttask').dblclick()
  const expand = page.getByRole('button', { name: '放大编辑', exact: true })
  const editor = page.locator('.tbbpm-designer-right-sider .monaco-editor').first()
  await expand.click()
  await expectFocused(editor)
  const collapse = page.getByRole('button', { name: '收起编辑器', exact: true })
  await expect(collapse).toBeInViewport()
  await expect.poll(async () => (await editor.boundingBox())!.height).toBeGreaterThan(500)
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(391)
  await collapse.click()
  await expect(expand).toBeVisible()
  await expectFocused(editor)
})

test('expanding the script editor keeps one Monaco model, cursor and undo history', async ({
  page,
}) => {
  const errors = trackErrors(page)
  await openFixture(page, 'tbbpm')
  const editor = await selectScript(page, 'tbbpm', 'first')
  const original = await editor.elementHandle()
  const expand = page.getByRole('button', { name: '放大编辑', exact: true })
  const collapse = page.getByRole('button', { name: '收起编辑器', exact: true })
  const modifier = await page.evaluate(() =>
    navigator.userAgent.includes('Macintosh') ? 'Meta' : 'Control'
  )
  await replaceMonacoText(editor, LONG_SOURCE)
  await page.keyboard.press(`${modifier}+End`)
  await endTextEdit(page)
  await expand.click()
  await expect(collapse).toBeVisible()
  await expectFocused(editor)
  await expect.poll(async () => (await editor.boundingBox())!.width).toBeGreaterThan(800)
  await page.keyboard.type('//expanded')
  await endTextEdit(page)
  await expect.poll(() => readSource(editor)).toBe(`${LONG_SOURCE}//expanded`)
  await page.keyboard.press(`${modifier}+S`)
  await expect(page.getByRole('button', { name: '已保存', exact: true })).toBeVisible()
  await expectFocused(editor)
  await page.keyboard.press('Escape')
  await expect(expand).toBeVisible()
  await expectFocused(editor)
  await expect.poll(async () => (await editor.boundingBox())!.width).toBeLessThan(500)
  expect(await editor.evaluate((element, first) => element === first, original)).toBe(true)
  await expand.click()
  await expectFocused(editor)
  await page.keyboard.press(`${modifier}+Z`)
  await expect.poll(() => readSource(editor)).toBe(LONG_SOURCE)
  await collapse.click()
  await expect(expand).toBeVisible()
  await expectFocused(editor)
  expect(await editor.evaluate((element, first) => element === first, original)).toBe(true)
  await assertNoPageErrors(errors)
})

for (const model of ['tbbpm', 'bpmn'] as const) {
  test(`${model} long script editing preserves saves and respects document undo boundaries`, async ({
    page,
  }, testInfo) => {
    const errors = trackErrors(page)
    const writes: string[] = []
    await page.route(
      (url) => url.pathname.startsWith('/api/'),
      async (route) => {
        const request = route.request()
        if (!['GET', 'HEAD'].includes(request.method()))
          writes.push(`${request.method()} ${request.url()}`)
        await route.fulfill({ status: 503, contentType: 'application/json', body: '{}' })
      }
    )
    await openFixture(page, model)
    let editor = await selectScript(page, model, 'first')
    const modifier = await page.evaluate(() =>
      navigator.userAgent.includes('Macintosh') ? 'Meta' : 'Control'
    )
    await replaceMonacoText(editor, LONG_SOURCE)
    await page.keyboard.press(`${modifier}+End`)
    await page.keyboard.type('\n// retained editing session')
    await endTextEdit(page)
    const edited = `${LONG_SOURCE}\n// retained editing session`
    await expect.poll(() => readSource(editor)).toBe(edited)
    await saveFromEditor(page, editor, modifier)

    await page.keyboard.press(`${modifier}+Z`)
    await expect.poll(() => readSource(editor)).not.toBe(edited)
    await page.keyboard.press(`${modifier}+Shift+Z`)
    await expect.poll(() => readSource(editor)).toBe(edited)
    editor = await selectScript(page, model, 'second')
    await expect.poll(() => readSource(editor)).toBe(SECOND_SOURCE)
    editor = await selectScript(page, model, 'first')
    await expect.poll(() => readSource(editor)).toBe(edited)
    const finalSource = await verifyHistoryBoundary(page, editor, edited, modifier)
    await saveFromEditor(page, editor, modifier)

    const rawFinalSource = await readRawSource(editor)
    expect(rawFinalSource.replace(/\r\n/g, '\n')).toBe(finalSource)
    const exported = await exportDesignerXml(page)
    await expectTaskScriptSource(page, exported, rawFinalSource, 'first')
    await expectTaskScriptSource(page, exported, SECOND_SOURCE, 'second')
    await page.reload()
    await expect(page.locator('.x6-graph')).toBeVisible({ timeout: 25_000 })
    const reopened = await exportDesignerXml(page)
    expect(reopened).toBe(exported)
    await expectTaskScriptSource(page, reopened, rawFinalSource, 'first')
    await expectTaskScriptSource(page, reopened, SECOND_SOURCE, 'second')
    expect(writes).toEqual([])
    await testInfo.attach('page-errors', {
      body: JSON.stringify(errors.map((error) => error.message)),
      contentType: 'application/json',
    })
    await assertNoPageErrors(errors)
  })
}
