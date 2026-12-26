import { expect, test, type Page } from '@playwright/test'

import type { components } from '../../src/shared/contracts/generated/workbenchServerOpenApi'

const fixture: components['schemas']['ExampleResponse'] = {
  id: 'experience-recovery',
  name: 'Recovery fixture',
  description: 'A self-contained flow for the detail recovery journey.',
  category: 'basics',
  duration: '5 minutes',
  difficulty: 1,
  level: 0,
  tags: [],
  modelType: 'BPMN',
  code: `<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" targetNamespace="urn:example">
  <process id="experience-recovery" isExecutable="true">
    <startEvent id="start"/>
    <exclusiveGateway id="choice" default="other"/>
    <endEvent id="end"/>
    <sequenceFlow id="first" sourceRef="start" targetRef="choice"/>
    <sequenceFlow id="selected" sourceRef="choice" targetRef="end">
      <conditionExpression xsi:type="tFormalExpression" language="java">true</conditionExpression>
    </sequenceFlow>
    <sequenceFlow id="other" sourceRef="choice" targetRef="end"/>
  </process>
</definitions>`,
  overview: '',
  documentation: '',
  explanation: '',
  nextSteps: '',
  keyConcepts: [],
  whatYouWillLearn: [],
}
const detailPath = '/learn/examples/' + fixture.id

async function installCatalog(
  page: Page,
  { code = fixture.code, failFirst = false, durable = false } = {}
) {
  const example = { ...fixture, code }
  let detailReads = 0
  await page.addInitScript(() => {
    if (location.protocol === 'http:' || location.protocol === 'https:') {
      localStorage.setItem('compileflow:language', 'zh')
    }
  })
  await page.route('**/api/examples', (route) => route.fulfill({ json: [example] }))
  await page.route('**/api/examples/' + example.id, (route) => {
    detailReads += 1
    return route.fulfill(
      failFirst && detailReads === 1
        ? { status: 503, json: { message: 'Catalog temporarily unavailable' } }
        : { json: example }
    )
  })
  await page.route('**/api/execution-capabilities', (route) =>
    route.fulfill({
      json: {
        target: durable ? 'DURABLE' : 'PROCESS',
        environment: 'PREVIEW',
        admissionEnabled: durable,
        previewEnabled: true,
        resultsEnabled: false,
        operatorEnabled: false,
        routeCompletion: durable ? 'AUTHORITY_VISIBLE' : 'LOCAL_EXECUTABLE',
      },
    })
  )
  return () => detailReads
}

test('recovers the same detail, creates one local draft and persists edits after leaving', async ({
  page,
}) => {
  test.setTimeout(60_000)
  const detailReads = await installCatalog(page, { failFirst: true })
  await page.goto(detailPath)
  const retry = page.getByRole('button', { name: /^重\s*试$/ })
  await expect(retry).toBeEnabled()
  expect(detailReads()).toBe(1)
  await retry.click()
  await expect(page.getByRole('heading', { name: fixture.name, exact: true })).toBeVisible()
  expect(detailReads()).toBe(2)
  await expect(page).toHaveURL(detailPath)
  await page.getByRole('button', { name: '在设计器中打开', exact: true }).click()
  await expect(page).toHaveURL(/source=workspaceProcess/)
  await expect(page.locator('.x6-node')).toHaveCount(3)
  await expect(page.locator('.x6-edge')).toHaveCount(3)
  const stableUrl = page.url()
  const id = new URL(stableUrl).searchParams.get('processId')
  expect(id).toBeTruthy()
  await page.reload()
  await expect(page).toHaveURL(stableUrl)
  await expect(page.locator('.x6-node')).toHaveCount(3)

  const title = page.getByRole('button', { name: '重命名流程' })
  await title.click()
  const input = page.getByRole('searchbox', { name: '重命名流程' })
  await input.fill('Recovered draft')
  await input.press('Enter')
  await expect(title).toContainText('Recovered draft')
  await page.getByRole('button', { name: '返回构建' }).click()
  await page.getByRole('dialog').getByRole('button', { name: '保存并离开' }).click()
  await expect(page).toHaveURL(/\/build$/)
  const saved = page.getByRole('button', { name: '打开 Recovered draft', exact: true })
  await expect(saved).toHaveCount(1)
  await expect(page.getByRole('button', { name: '打开 ' + fixture.name, exact: true })).toHaveCount(
    0
  )
  await saved.click()
  await expect(page).toHaveURL(stableUrl)
  await expect(title).toContainText('Recovered draft')
})

for (const durable of [false, true]) {
  test(
    'blank source cannot open or execute in ' + (durable ? 'Durable' : 'Process') + ' mode',
    async ({ page }) => {
      await installCatalog(page, { code: '  \n\t', durable })
      await page.goto(detailPath)
      const actions = page.getByRole('region', { name: '快捷操作', exact: true })
      await expect(
        actions.getByRole('button', { name: '在设计器中打开', exact: true })
      ).toBeDisabled()
      await expect(actions.getByRole('button', { name: /执行/ })).toBeDisabled()
      await expect(actions.getByRole('button', { name: /下载/ })).toBeDisabled()
      await page.getByRole('tab', { name: '执行', exact: true }).click()
      await expect(page.getByRole('tabpanel', { name: '执行', exact: true })).toContainText(
        '此示例没有可用的源码。'
      )
      await expect(
        page.getByRole('tabpanel', { name: '执行', exact: true }).getByRole('button')
      ).toHaveCount(0)
    }
  )
}
