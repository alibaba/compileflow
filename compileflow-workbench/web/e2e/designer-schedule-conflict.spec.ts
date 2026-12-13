import { expect, type Page, test } from '@playwright/test'

import { exportDesignerXml, TIMEOUT } from './journey-helpers'

type Model = 'tbbpm' | 'bpmn'

const expression = 'requestWindowDurationProvidedByTheCallingApplicationForThisStep'
const literal = 'PT45S'

const scenarios = [
  {
    name: 'TBBPM Wait',
    model: 'tbbpm',
    literalKey: 'timeout',
    expressionKey: 'timeoutExpression',
    selector: '等待截止方式',
    option: '相对超时表达式',
    task: `<waitTask id="task" name="Wait for receipt" timeout="${literal}" timeoutExpression="${expression}"><transition to="end"/></waitTask>`,
  },
  {
    name: 'BPMN Receive',
    model: 'bpmn',
    literalKey: 'timeout',
    expressionKey: 'timeoutExpression',
    selector: '等待截止方式',
    option: '相对超时表达式',
    task: `<bpmn:receiveTask id="task" name="Wait for receipt" messageRef="receipt" cf:timeout="${literal}" cf:timeoutExpression="${expression}"/>`,
  },
  {
    name: 'TBBPM Timer',
    model: 'tbbpm',
    literalKey: 'duration',
    expressionKey: 'durationExpression',
    selector: '定时方式',
    option: '时长表达式',
    task: `<timerTask id="task" name="Cooldown" duration="${literal}" durationExpression="${expression}"><transition to="end"/></timerTask>`,
  },
] as const

function fixture(model: Model, task: string) {
  const variable = `name="${expression}" dataType="java.time.Duration" inOutType="param"`
  if (model === 'tbbpm') {
    return `<bpm code="schedule.conflict" name="Schedule conflict">
      <var ${variable}/><start id="start"><transition to="task"/></start>
      ${task}<end id="end"/>
    </bpm>`
  }
  return `<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
      xmlns:cf="http://www.compileflow.org" targetNamespace="urn:compileflow:schedule-conflict">
    <bpmn:message id="receipt" name="receipt.ready"/>
    <bpmn:process id="schedule.conflict" name="Schedule conflict" isExecutable="true">
      <bpmn:extensionElements><cf:var ${variable}/></bpmn:extensionElements>
      <bpmn:startEvent id="start"/>${task}<bpmn:endEvent id="end"/>
      <bpmn:sequenceFlow id="enter" sourceRef="start" targetRef="task"/>
      <bpmn:sequenceFlow id="leave" sourceRef="task" targetRef="end"/>
    </bpmn:process>
  </bpmn:definitions>`
}

async function selectTask(page: Page, model: Model) {
  await page.getByRole('button', { name: '搜索节点（Ctrl+F）' }).click()
  const search = page.getByRole('dialog').filter({ hasText: '搜索节点' })
  await search.getByRole('searchbox', { name: '搜索节点' }).fill('task')
  await search
    .locator('.node-search-result-item')
    .filter({ has: page.locator('.node-search-meta-code').filter({ hasText: /^task$/ }) })
    .click()
  const panel = page.locator(`.${model}-designer-right-sider`)
  await panel.locator('.ant-tabs-tab').nth(1).click()
  return panel
}

async function taskAttributes(page: Page) {
  const xml = await exportDesignerXml(page)
  return page.evaluate((source) => {
    const doc = new DOMParser().parseFromString(source, 'application/xml')
    const task = [...doc.getElementsByTagName('*')].find(
      (element) => element.getAttribute('id') === 'task'
    )
    if (!task) throw new Error('Task missing from exported XML')
    return Object.fromEntries(
      [...task.attributes].map((attribute) => [attribute.localName, attribute.value])
    )
  }, xml)
}

for (const scenario of scenarios) {
  test(`${scenario.name}: inspect all conflicting schedule values before resolving and saving`, async ({
    page,
  }, testInfo) => {
    test.setTimeout(90_000)
    await page.setViewportSize({ width: 1440, height: 900 })
    await page.addInitScript(() => localStorage.setItem('compileflow:language', 'zh'))
    await page.goto(`/build/designer?modelType=${scenario.model}&source=new`)
    await page.waitForURL(
      (url) =>
        url.searchParams.get('source') === 'workspaceProcess' && url.searchParams.has('processId'),
      { timeout: TIMEOUT }
    )
    await expect(page.locator('.x6-graph')).toBeVisible({ timeout: TIMEOUT })
    const [chooser] = await Promise.all([
      page.waitForEvent('filechooser'),
      (async () => {
        await page.locator('.header-more-btn').click()
        await page.getByText('导入 XML', { exact: true }).click()
      })(),
    ])
    await chooser.setFiles({
      name: `schedule.${scenario.model === 'tbbpm' ? 'bpm' : 'bpmn'}`,
      mimeType: 'application/xml',
      buffer: Buffer.from(fixture(scenario.model, scenario.task)),
    })
    await expect(
      page.locator('.ant-message-notice').filter({ hasText: 'XML 已导入' })
    ).toBeVisible()
    let panel = await selectTask(page, scenario.model)
    const conflict = panel.getByRole('region', { name: '冲突的时间配置', exact: true })
    await expect(conflict).toContainText('选择前请核对当前值，其他已配置的来源将被清除。')
    await expect(conflict.locator('code')).toHaveText([literal, expression])
    expect(await taskAttributes(page)).toMatchObject({
      [scenario.literalKey]: literal,
      [scenario.expressionKey]: expression,
    })

    for (const [width, theme] of [
      [390, 'light'],
      [320, 'dark'],
    ] as const) {
      await page.setViewportSize({ width, height: 900 })
      await page.evaluate((value) => {
        localStorage.setItem('compileflow:theme', value)
        window.dispatchEvent(
          Object.assign(new Event('storage'), { key: 'compileflow:theme', newValue: value })
        )
      }, theme)
      await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
      const expand = page.getByRole('button', { name: '展开属性面板', exact: true })
      await expect
        .poll(async () => (await expand.isVisible()) || (await conflict.isVisible()))
        .toBe(true)
      if (await expand.isVisible()) await expand.click()
      await conflict.scrollIntoViewIfNeeded()
      await expect(conflict.locator('code')).toHaveText([literal, expression])
      await expect
        .poll(() => conflict.evaluate((element) => element.scrollWidth <= element.clientWidth + 1))
        .toBe(true)
      await expect
        .poll(() =>
          panel
            .locator('.right-panel-content')
            .evaluate((element) => element.scrollWidth <= element.clientWidth + 2)
        )
        .toBe(true)
      await testInfo.attach(`conflict-${width}-${theme}`, {
        body: await conflict.screenshot(),
        contentType: 'image/png',
      })
    }

    await page.setViewportSize({ width: 1440, height: 900 })
    const expand = page.getByRole('button', { name: '展开属性面板', exact: true })
    if (await expand.isVisible()) await expand.click()
    await panel.getByRole('combobox', { name: scenario.selector, exact: true }).click()
    const dropdown = page.locator('.ant-select-dropdown:not(.ant-select-dropdown-hidden)')
    await expect(dropdown).toBeVisible()
    await expect(dropdown).not.toHaveClass(/ant-slide-up-(?:appear|enter)/)
    await dropdown.getByText(scenario.option, { exact: true }).click()
    await expect(conflict).toHaveCount(0)
    await expect(panel.getByRole('textbox', { name: scenario.option, exact: true })).toHaveValue(
      expression
    )

    const resolved = await taskAttributes(page)
    expect(resolved).not.toHaveProperty(scenario.literalKey)
    expect(resolved[scenario.expressionKey]).toBe(expression)
    await page.getByRole('button', { name: /^保存/ }).click()
    await expect(page.getByRole('button', { name: '已保存', exact: true })).toBeVisible()
    await page.reload()
    await expect(page.locator('.x6-graph')).toBeVisible({ timeout: TIMEOUT })
    panel = await selectTask(page, scenario.model)
    await expect(panel.getByRole('region', { name: '冲突的时间配置' })).toHaveCount(0)
    await expect(panel.getByRole('textbox', { name: scenario.option, exact: true })).toHaveValue(
      expression
    )
    expect(await taskAttributes(page)).toEqual(resolved)
  })
}
