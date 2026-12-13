import { expect, test, type Page } from '@playwright/test'

import { assertNoPageErrors, exportDesignerXml, trackErrors } from './journey-helpers'

const definition =
  '<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" ' +
  'id="messageModel" targetNamespace="urn:compileflow:message-review">' +
  '<bpmn:message id="initialMessage" name="payment.initial"/>' +
  '<bpmn:process id="message.review" name="Message review" isExecutable="true">' +
  '<bpmn:startEvent id="start"/>' +
  '<bpmn:receiveTask id="receiver" name="Payment receipt" messageRef="initialMessage"/>' +
  '<bpmn:endEvent id="end"/>' +
  '<bpmn:sequenceFlow id="enter" sourceRef="start" targetRef="receiver"/>' +
  '<bpmn:sequenceFlow id="leave" sourceRef="receiver" targetRef="end"/>' +
  '</bpmn:process></bpmn:definitions>'

async function selectReceiver(page: Page) {
  await page.getByTestId('designer-tab-visual').click()
  await page.getByRole('button', { name: '搜索节点（Ctrl+F）', exact: true }).click()
  const search = page.getByRole('dialog').filter({ hasText: '搜索节点' })
  await search.getByRole('searchbox', { name: '搜索节点', exact: true }).fill('receiver')
  await search
    .locator('.node-search-result-item')
    .filter({
      has: page.locator('.node-search-meta-code').filter({ hasText: /^receiver$/ }),
    })
    .click()
  const properties = page.locator('.bpmn-designer-right-sider')
  await properties.locator('.ant-tabs-tab').nth(1).click()
  return properties.getByRole('tabpanel')
}

async function messageFacts(page: Page, xml: string) {
  return page.evaluate((source) => {
    const document = new DOMParser().parseFromString(source, 'application/xml')
    const messages = Array.from(document.getElementsByTagNameNS('*', 'message')).map((message) => ({
      id: message.getAttribute('id'),
      name: message.getAttribute('name'),
    }))
    const ids = Array.from(document.querySelectorAll('[id]')).map((element) =>
      element.getAttribute('id')
    )
    return {
      parserErrors: document.getElementsByTagName('parsererror').length,
      definitionsId: document.documentElement.getAttribute('id'),
      processId: document.getElementsByTagNameNS('*', 'process')[0]?.getAttribute('id'),
      messageRef: document.querySelector('[id="receiver"]')?.getAttribute('messageRef'),
      messages,
      duplicateIds: ids.filter((id, index) => ids.indexOf(id) !== index),
    }
  }, xml)
}

test('BPMN message ID repair preserves declarations and the saved receiveTask reference', async ({
  page,
}, testInfo) => {
  test.setTimeout(90_000)
  const errors = trackErrors(page)
  const writes: string[] = []
  await page.addInitScript(() => localStorage.setItem('compileflow:language', 'zh'))
  await page.setViewportSize({ width: 1440, height: 1000 })
  await page.route(
    (url) => url.pathname.startsWith('/api/'),
    async (route) => {
      if (route.request().method() !== 'GET') writes.push(route.request().method())
      await route.fulfill({ status: 503, json: {} })
    }
  )
  await page.goto('/build/designer?modelType=bpmn&source=new')
  await expect(page).toHaveURL(
    /source=workspaceProcess.*processId=|processId=.*source=workspaceProcess/
  )
  await expect(page.locator('.x6-graph')).toBeVisible()
  const workspaceXml = await exportDesignerXml(page)
  await testInfo.attach('workspace-owner-before-import.xml', {
    body: workspaceXml,
    contentType: 'application/xml',
  })
  const workspaceOwner = await messageFacts(page, workspaceXml)
  expect(workspaceOwner.parserErrors).toBe(0)
  expect(workspaceOwner.processId).toMatch(/^[A-Za-z][A-Za-z0-9._-]{0,127}$/)

  await page.locator('.header-more-btn').click()
  const chooser = page.waitForEvent('filechooser')
  await page.getByText('导入 XML', { exact: true }).click()
  await (
    await chooser
  ).setFiles({
    name: 'message-review.bpmn',
    mimeType: 'application/xml',
    buffer: Buffer.from(definition),
  })
  await expect(page.locator('.x6-node')).toHaveCount(3)
  const importedXml = await exportDesignerXml(page)
  await testInfo.attach('imported-message-definition.xml', {
    body: importedXml,
    contentType: 'application/xml',
  })
  const imported = await messageFacts(page, importedXml)
  const actualProcessId = imported.processId
  expect(actualProcessId).toMatch(/^[A-Za-z][A-Za-z0-9._-]{0,127}$/)
  expect(imported).toEqual({
    parserErrors: 0,
    definitionsId: 'messageModel',
    processId: workspaceOwner.processId,
    messageRef: 'initialMessage',
    messages: [{ id: 'initialMessage', name: 'payment.initial' }],
    duplicateIds: [],
  })
  if (!actualProcessId)
    throw new Error('The imported document must retain its workspace process ID')
  let pane = await selectReceiver(page)
  let reference = pane.getByRole('combobox', { name: '消息 ID（messageRef）', exact: true })
  let eventName = pane.getByRole('textbox', { name: '运行时事件名', exact: true })
  await expect(reference).toHaveValue('initialMessage')
  await expect(eventName).toHaveValue('payment.initial')

  for (const invalid of ['messageModel', actualProcessId, 'receiver', 'enter', 'wrong id']) {
    await reference.fill(invalid)
    await reference.press('Tab')
    await expect(reference).toHaveValue(invalid)
    await expect(eventName).toBeDisabled()
    const expectedError =
      invalid === 'wrong id'
        ? `BPMN ID ${invalid} 必须是合法的 XML NCName。重命名时请同步检查连线、图形引用和外部触发方。`
        : `BPMN 消息 ID「${invalid}」已被文档中的其他元素使用`
    const currentError = pane
      .locator('.ant-form-item')
      .filter({
        has: page.getByRole('combobox', { name: '消息 ID（messageRef）', exact: true }),
      })
      .locator('.ant-form-item-explain-error')
      .filter({ hasText: expectedError })
    await expect(currentError).toBeVisible()
    await expect(currentError).toHaveText(expectedError)
  }
  let rejectedDownloads = 0
  const recordRejectedDownload = () => {
    rejectedDownloads += 1
  }
  page.on('download', recordRejectedDownload)
  try {
    await page.locator('.header-more-btn').click()
    await page.getByText('导出 XML', { exact: true }).click()
    const exportError = page.getByText('导出 XML 失败', { exact: true })
    await expect(exportError).toBeVisible()
    expect(rejectedDownloads).toBe(0)
    await testInfo.attach('invalid-export-rejection.json', {
      body: JSON.stringify({
        message: await exportError.innerText(),
        downloads: rejectedDownloads,
        messageRef: await reference.inputValue(),
        runtimeEventDisabled: await eventName.isDisabled(),
      }),
      contentType: 'application/json',
    })
  } finally {
    page.off('download', recordRejectedDownload)
  }
  await reference.fill('initialMessage')
  await reference.press('Tab')
  await expect(reference).toHaveValue('initialMessage')
  await expect(eventName).toBeEnabled()
  await expect(eventName).toHaveValue('payment.initial')
  const recoveredXml = await exportDesignerXml(page)
  await testInfo.attach('recovered-reference-without-new-declarations.xml', {
    body: recoveredXml,
    contentType: 'application/xml',
  })
  const recovered = await messageFacts(page, recoveredXml)
  expect(recovered).toEqual(imported)

  await reference.fill(' ConfirmedMessage ')
  await reference.press('Tab')
  await expect(reference).toHaveValue('ConfirmedMessage')
  await expect(eventName).toBeEnabled()
  await expect(eventName).toHaveValue('ConfirmedMessage')
  await eventName.fill('payment.confirmed')
  await eventName.press('ControlOrMeta+s')
  await expect(page.getByRole('button', { name: '已保存', exact: true })).toBeVisible()
  const savedUrl = page.url()
  await page.reload()
  await expect(page).toHaveURL(savedUrl)
  await expect(page.locator('.x6-node')).toHaveCount(3)

  pane = await selectReceiver(page)
  reference = pane.getByRole('combobox', { name: '消息 ID（messageRef）', exact: true })
  eventName = pane.getByRole('textbox', { name: '运行时事件名', exact: true })
  await expect(reference).toHaveValue('ConfirmedMessage')
  await expect(eventName).toHaveValue('payment.confirmed')
  const savedXml = await exportDesignerXml(page)
  await testInfo.attach('saved-and-reloaded-message-definition.xml', {
    body: savedXml,
    contentType: 'application/xml',
  })
  const saved = await messageFacts(page, savedXml)
  expect(saved).toEqual({
    parserErrors: 0,
    definitionsId: 'messageModel',
    processId: actualProcessId,
    messageRef: 'ConfirmedMessage',
    messages: [
      { id: 'initialMessage', name: 'payment.initial' },
      { id: 'ConfirmedMessage', name: 'payment.confirmed' },
    ],
    duplicateIds: [],
  })
  expect(writes).toEqual([])
  await assertNoPageErrors(errors)
})
