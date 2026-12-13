import { expect, type Locator, type Page } from '@playwright/test'

/** Replace through a native clipboard gesture, then read the editor's public API. */
export async function replaceMonacoText(editor: Locator, value: string): Promise<void> {
  await expect(editor).toBeVisible({ timeout: 60_000 })
  const page = editor.page()
  const clipboardSource = await page.evaluateHandle((text) => {
    const source = document.createElement('textarea')
    source.value = text
    document.body.append(source)
    source.focus()
    source.select()
    return source
  }, value)
  try {
    await page.keyboard.press('ControlOrMeta+C')
  } finally {
    await clipboardSource.evaluate((element) => element.remove())
    await clipboardSource.dispose()
  }

  // The virtual text layer can extend outside the visible editor viewport.
  await editor.click()
  const input = editor.locator('textarea.inputarea:focus, .native-edit-context:focus')
  await expect(input).toBeFocused()

  // Monaco uses the browser UA for its platform. ControlOrMeta instead uses the
  // Playwright host, which can differ from the emulated desktop device's UA.
  const selectAll = await editor.evaluate(() => {
    const userAgent = navigator.userAgent
    const appleKeyboard =
      userAgent.includes('Macintosh') ||
      (/iPad|iPhone/.test(userAgent) && navigator.maxTouchPoints > 0)
    return appleKeyboard ? 'Meta+A' : 'Control+A'
  })
  await input.press(selectAll)
  await expect(input).toBeFocused()
  // Native paste preserves literal XML and works where synthetic clipboard events are ignored.
  await page.keyboard.press('ControlOrMeta+V')

  await expect
    .poll(() =>
      editor.evaluate((element) => {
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
        const instance = monaco?.editor
          .getEditors()
          .find((candidate) => candidate.getDomNode() === element)
        if (!instance)
          throw new Error('The mounted Monaco editor is unavailable through its public API')
        return instance.getValue().replace(/\r\n/g, '\n')
      })
    )
    .toBe(value.replace(/\r\n/g, '\n'))
}

/** Assert the complete script from an XML string downloaded through the export UI. */
export async function expectTaskScriptSource(
  page: Page,
  xml: string,
  expected: string,
  nodeId?: string
): Promise<void> {
  const source = await page.evaluate(
    ({ xml, nodeId }) => {
      const document = new DOMParser().parseFromString(xml, 'application/xml')
      if (document.querySelector('parsererror')) throw new Error('Export was not valid XML')
      const tasks = [...document.getElementsByTagName('*')].filter(
        (element) =>
          element.localName === 'scriptTask' &&
          (nodeId === undefined || element.getAttribute('id') === nodeId)
      )
      const texts = tasks.flatMap((task) => {
        const children = [...task.children]
        const scripts = children.filter((child) => child.localName === 'script')
        if (scripts.length > 0) return scripts.map((script) => script.textContent ?? '')
        return children
          .filter((child) => child.localName === 'action')
          .flatMap((action) =>
            [...action.children]
              .filter((child) => child.localName === 'code')
              .map((code) => code.textContent ?? '')
          )
      })
      return { taskCount: tasks.length, texts }
    },
    { xml, nodeId }
  )
  expect(source.taskCount).toBe(1)
  expect(source.texts).toEqual([expected])
}
