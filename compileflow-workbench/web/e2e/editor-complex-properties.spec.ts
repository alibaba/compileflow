import { expect, type Locator, type Page, test } from '@playwright/test'

import { exportDesignerXml } from './journey-helpers'
import { expectTaskScriptSource, replaceMonacoText } from './monaco-test-helpers'

const TIMEOUT = 20_000

const ACTION_CASES = [
  { modelType: 'tbbpm', nodeLabel: '自动任务', implementation: 'bean' },
  { modelType: 'tbbpm', nodeLabel: '脚本任务', implementation: 'script' },
  { modelType: 'bpmn', nodeLabel: '服务任务', implementation: 'bean' },
  { modelType: 'bpmn', nodeLabel: '脚本任务', implementation: 'script' },
] as const

const CONTAINER_CASES = [
  {
    modelType: 'tbbpm',
    outerLabel: '内嵌 BPM',
    innerLabel: '条件循环',
    childField: '内部节点',
    innerChildField: '循环体节点',
    outerTag: 'subBpm',
  },
  {
    modelType: 'tbbpm',
    outerLabel: '条件循环',
    innerLabel: '集合遍历',
    childField: '循环体节点',
    innerChildField: '循环体节点',
    outerTag: 'while',
  },
  {
    modelType: 'tbbpm',
    outerLabel: '集合遍历',
    innerLabel: '内嵌 BPM',
    childField: '循环体节点',
    innerChildField: '内部节点',
    outerTag: 'foreach',
  },
  {
    modelType: 'bpmn',
    outerLabel: '嵌入式子流程',
    innerLabel: '嵌入式子流程',
    childField: '直属子节点',
    innerChildField: '直属子节点',
    outerTag: 'bpmn:subProcess',
  },
] as const

async function gotoDesigner(page: Page, modelType: 'tbbpm' | 'bpmn') {
  await page.goto(`/build/designer?modelType=${modelType}&source=new`)
  await page.waitForURL(
    (url) =>
      url.searchParams.get('source') === 'workspaceProcess' && url.searchParams.has('processId'),
    { timeout: TIMEOUT }
  )
  await expect(page.locator('.x6-graph')).toBeVisible({ timeout: TIMEOUT })
}

async function paletteItem(page: Page, label: string): Promise<Locator> {
  const item = page.locator('.drag-palette-item').filter({ hasText: label }).first()
  if (!(await item.isVisible())) {
    const category = page
      .locator('.palette-category-title, .ant-collapse-header')
      .filter({ hasText: /任务|组合|循环|子流程/ })
    for (let index = 0; index < (await category.count()) && !(await item.isVisible()); index += 1) {
      await category.nth(index).click()
    }
  }
  await expect(item).toBeVisible({ timeout: TIMEOUT })
  return item
}

async function addNode(page: Page, label: string) {
  const item = await paletteItem(page, label)
  const nodes = page.locator('.x6-node')
  const count = await nodes.count()
  await item.focus()
  await page.keyboard.press('Enter')
  await expect(nodes).toHaveCount(count + 1, { timeout: TIMEOUT })
}

function propertyPanel(page: Page, modelType: 'tbbpm' | 'bpmn') {
  return page.locator(`.${modelType}-designer-right-sider`)
}

async function openSpecificProperties(page: Page, modelType: 'tbbpm' | 'bpmn') {
  const panel = propertyPanel(page, modelType)
  await panel.locator('.ant-tabs-tab').nth(1).click()
  const pane = panel.getByRole('tabpanel')
  await expect(pane).toBeVisible({ timeout: TIMEOUT })
  return pane
}

async function selectCanvasNode(page: Page, name: string) {
  await page.getByRole('button', { name: '搜索节点（Ctrl+F）' }).click()
  const dialog = page.getByRole('dialog').filter({ hasText: '搜索节点' })
  await dialog.getByRole('searchbox', { name: '搜索节点' }).fill(name)
  await dialog.locator('.node-search-result-title').getByText(name, { exact: true }).click()
}

async function selectOption(scope: Locator, label: string | RegExp, option: string | RegExp) {
  await scope.getByRole('combobox', { name: label, exact: typeof label === 'string' }).click()
  await scope
    .page()
    .locator('.ant-select-dropdown:visible .ant-select-item-option-content')
    .filter({ hasText: option })
    .click()
}

async function addProcessVariable(page: Page, name: string, type = 'java.lang.String') {
  await page.getByRole('button', { name: /变量管理/ }).click()
  const variables = page.getByRole('dialog', { name: /流程变量/ })
  await expect(variables).toBeVisible({ timeout: TIMEOUT })
  // The child button can appear stable while the enclosing modal is still entering.
  await expect(variables).not.toHaveClass(/ant-zoom-(?:appear|enter)/, { timeout: TIMEOUT })
  await variables.getByRole('button', { name: /添加变量/ }).click()
  const editor = page.getByRole('dialog', { name: /添加变量/ })
  await expect(editor).toBeVisible({ timeout: TIMEOUT })
  await expect(editor).not.toHaveClass(/ant-zoom-(?:appear|enter)/, { timeout: TIMEOUT })
  await editor.getByRole('textbox', { name: /变量名/ }).fill(name)
  await editor.getByRole('textbox', { name: '数据类型（Java 类型）' }).fill(type)
  await editor.getByRole('button', { name: /保\s*存/ }).click()
  await expect(variables.getByText(name)).toBeVisible({ timeout: TIMEOUT })
  await variables.getByRole('button', { name: /关闭/ }).click()
}

function tbbpmContainerXml(outerTag: string, innerTag: string): string {
  const attributes = (tag: string) => {
    if (tag === 'while') return ' condition="active" maxIterations="10"'
    if (tag === 'foreach') {
      return ' collection="items" item="item" itemType="java.lang.String"'
    }
    return ''
  }
  return `<?xml version="1.0" encoding="UTF-8"?>
<bpm code="nested_scopes" name="Nested scopes">
  <var name="items" dataType="java.util.List" inOutType="param"/>
  <start id="rootStart"><transition to="outer"/></start>
  <${outerTag} id="outer" name="Outer scope"${attributes(outerTag)}>
    <transition to="rootEnd"/>
    <start id="outerStart"><transition to="inner"/></start>
    <${innerTag} id="inner" name="Inner scope"${attributes(innerTag)}>
      <transition to="outerEnd"/>
      <start id="innerStart"><transition to="innerEnd"/></start>
      <end id="innerEnd"/>
    </${innerTag}>
    <end id="outerEnd"/>
  </${outerTag}>
  <end id="rootEnd"/>
</bpm>`
}

const NESTED_BPMN = `<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
  xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI"
  xmlns:dc="http://www.omg.org/spec/DD/20100524/DC"
  xmlns:di="http://www.omg.org/spec/DD/20100524/DI"
  xmlns:cf="http://www.compileflow.org"
  xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
  id="Definitions_nested" targetNamespace="urn:compileflow:test">
  <bpmn:process id="nested_scopes" name="Nested scopes" isExecutable="true">
    <bpmn:startEvent id="rootStart"/>
    <bpmn:subProcess id="outer" name="Outer scope">
      <bpmn:startEvent id="outerStart"/>
      <bpmn:subProcess id="inner" name="Inner scope">
        <bpmn:startEvent id="innerStart"/>
        <bpmn:endEvent id="innerEnd"/>
        <bpmn:sequenceFlow id="innerFlow" sourceRef="innerStart" targetRef="innerEnd"/>
      </bpmn:subProcess>
      <bpmn:endEvent id="outerEnd"/>
      <bpmn:sequenceFlow id="outerIn" sourceRef="outerStart" targetRef="inner"/>
      <bpmn:sequenceFlow id="outerOut" sourceRef="inner" targetRef="outerEnd"/>
    </bpmn:subProcess>
    <bpmn:endEvent id="rootEnd"/>
    <bpmn:sequenceFlow id="rootIn" sourceRef="rootStart" targetRef="outer"/>
    <bpmn:sequenceFlow id="rootOut" sourceRef="outer" targetRef="rootEnd"/>
  </bpmn:process>
</bpmn:definitions>`

async function importXml(page: Page, modelType: 'tbbpm' | 'bpmn', xml: string) {
  const [fileChooser] = await Promise.all([
    page.waitForEvent('filechooser'),
    (async () => {
      await page.locator('.header-more-btn').click()
      await page.getByText('导入 XML').click()
    })(),
  ])
  await fileChooser.setFiles({
    name: modelType === 'tbbpm' ? 'nested.bpm' : 'nested.bpmn',
    mimeType: 'application/xml',
    buffer: Buffer.from(xml),
  })
  await expect(page.locator('.ant-message-notice').filter({ hasText: 'XML 已导入' })).toBeVisible()
  await expect(page.locator('.x6-node').filter({ hasText: 'Outer scope' })).toBeVisible()
}

async function fillScriptSource(scope: Locator, source: string) {
  const editor = scope.locator('.monaco-editor')
  await replaceMonacoText(editor, source)
  await expect(editor.locator('.view-lines')).toContainText(source)
}

test.describe('complex action properties', () => {
  // Allow the 60s Monaco load plus the complete property-editing and XML round-trip.
  test.describe.configure({ timeout: 120_000 })

  for (const modelType of ['tbbpm', 'bpmn'] as const) {
    test(`${modelType} writes a new class method action to XML`, async ({ page }) => {
      await gotoDesigner(page, modelType)
      await addNode(page, modelType === 'tbbpm' ? '自动任务' : '服务任务')
      const pane = await openSpecificProperties(page, modelType)
      await pane.getByRole('textbox', { name: 'Java 类名' }).fill('com.example.Processor')
      await pane.getByRole('textbox', { name: '方法名（可选）' }).fill('run')
      await page.getByRole('button', { name: /^保存/ }).click()
      await expect(page.getByRole('button', { name: '已保存', exact: true })).toBeVisible()
      await page.reload()
      const xml = await exportDesignerXml(page)
      expect(xml).toMatch(
        /<(?:cf:)?action type="class" class="com\.example\.Processor" method="run"/
      )
    })
  }

  for (const actionCase of ACTION_CASES) {
    test(`${actionCase.modelType} ${actionCase.nodeLabel}: action, policies and mappings round-trip`, async ({
      page,
    }) => {
      await gotoDesigner(page, actionCase.modelType)
      await addNode(page, actionCase.nodeLabel)
      const pane = await openSpecificProperties(page, actionCase.modelType)

      if (actionCase.implementation === 'bean') {
        await selectOption(pane, '动作类型', 'Bean')
        await pane.getByRole('textbox', { name: 'Bean 名称' }).fill('orderService')
        await pane.getByRole('textbox', { name: 'Java 类名' }).fill('com.example.OrderService')
        await pane.getByRole('textbox', { name: '方法名（可选）' }).fill('submit')
      } else {
        await expect(pane.getByRole('combobox', { name: '动作类型', exact: true })).toHaveCount(0)
        await pane.getByRole('combobox', { name: '语言' }).fill('qlexpress')
        await fillScriptSource(pane, 'resultValue = amount;')
        await fillScriptSource(pane, 'resultValue = amount + 1;')
      }

      await pane.getByRole('switch', { name: '启用调用策略' }).click()
      await pane.getByRole('textbox', { name: '调用总超时' }).fill('PT20S')
      await pane.getByRole('spinbutton', { name: '最大调用次数' }).fill('3')
      const ordinaryXml = await exportDesignerXml(page)
      if (actionCase.implementation === 'script')
        await expectTaskScriptSource(page, ordinaryXml, 'resultValue = amount + 1;')
      expect(ordinaryXml).toMatch(/<(?:cf:)?invocationPolicy timeout="PT20S"/)
      expect(ordinaryXml).toContain('maxAttempts="3"')

      await selectOption(pane, '执行语义', '持久化外部操作（effect）')
      await expect(
        pane.getByText('持久化操作不能使用普通调用策略。请删除该策略，或明确修改执行语义。')
      ).toBeVisible()
      await pane.getByRole('switch', { name: '启用调用策略' }).click()
      await expect(pane.getByRole('switch', { name: '启用调用策略' })).toHaveCount(0)
      await pane.getByRole('switch', { name: '配置操作恢复策略' }).click()
      await selectOption(pane, '恢复策略', '重试')
      await pane.getByRole('spinbutton', { name: '最大调度次数（含首次）' }).fill('4')
      await pane.getByRole('textbox', { name: '恢复延迟' }).fill('PT1S')

      await pane.getByRole('button', { name: /添加/ }).click()
      const firstMapping = pane.locator('.action-mapping-card').first()
      const inputLabel = actionCase.implementation === 'bean' ? '方法形参名' : '局部变量名'
      await firstMapping.getByRole('textbox', { name: inputLabel }).fill('requestValue')
      await firstMapping.getByRole('textbox', { name: '本流程表达式' }).fill('payload')
      await selectOption(firstMapping, '方向', '写回 (output)')
      await expect(firstMapping.getByRole('textbox', { name: '局部变量名' })).toHaveCount(0)
      await expect(firstMapping.getByRole('switch', { name: '使用字面量值' })).toHaveCount(0)
      await expect(firstMapping.getByRole('combobox', { name: '写入本流程变量' })).toBeVisible()
      await selectOption(firstMapping, '方向', '传入 (input)')
      await firstMapping.getByRole('textbox', { name: inputLabel }).fill('requestValue')
      await firstMapping.getByRole('textbox', { name: '本流程表达式' }).fill('payload')

      await pane.getByRole('button', { name: /添加/ }).click()
      await expect(pane.locator('.action-mapping-card')).toHaveCount(2)
      await pane.getByRole('button', { name: '删除 2' }).click()
      await expect(pane.locator('.action-mapping-card')).toHaveCount(1)

      const panelBox = await pane.boundingBox()
      const cardBox = await firstMapping.boundingBox()
      expect(panelBox).toBeTruthy()
      expect(cardBox).toBeTruthy()
      expect(cardBox!.x).toBeGreaterThanOrEqual(panelBox!.x)
      expect(cardBox!.x + cardBox!.width).toBeLessThanOrEqual(panelBox!.x + panelBox!.width + 1)

      const xml = await exportDesignerXml(page)
      if (actionCase.implementation === 'bean') {
        expect(xml).toContain('type="bean"')
        expect(xml).toContain('bean="orderService"')
        expect(xml).toContain('class="com.example.OrderService"')
      } else {
        expect(xml).toContain('qlexpress')
        expect(xml).toContain('resultValue = amount + 1;')
        await expectTaskScriptSource(page, xml, 'resultValue = amount + 1;')
      }
      expect(xml).toContain('execution="effect"')
      expect(xml).not.toMatch(/<(?:cf:)?invocationPolicy/)
      expect(xml).toMatch(/<(?:cf:)?effectPolicy recovery="retry" maxAttempts="4"/)
      expect(xml).toContain('recoveryDelay="PT1S"')
      expect(xml).toContain('source="payload"')
      expect(xml).toContain('target="requestValue"')
      if (actionCase.implementation === 'script') {
        const save = page.getByRole('button', { name: /^(?:保存(?:\s*\*)?|已保存)$/ })
        if (await save.isEnabled()) await save.click()
        await expect(page.getByRole('button', { name: '已保存', exact: true })).toBeVisible({
          timeout: TIMEOUT,
        })
        await page.reload()
        await expect(page.locator('.x6-node')).toHaveCount(1, { timeout: TIMEOUT })
        const savedXml = await exportDesignerXml(page)
        await expectTaskScriptSource(page, savedXml, 'resultValue = amount + 1;')
      }
    })
  }

  test('BPMN exposes process variables required by output mappings', async ({ page }) => {
    await gotoDesigner(page, 'bpmn')
    await addProcessVariable(page, 'resultValue')
    await page.getByRole('button', { name: /变量管理/ }).click()
    await expect(
      page.getByRole('dialog', { name: /流程变量/ }).getByText('resultValue')
    ).toBeVisible()
  })
})

for (const modelType of ['tbbpm', 'bpmn'] as const) {
  test(`${modelType} saves, reloads and exports callback fields with or without an explicit Wait outcome`, async ({
    page,
  }) => {
    test.setTimeout(90_000)
    await gotoDesigner(page, modelType)
    await addProcessVariable(page, 'reply')
    await addProcessVariable(
      page,
      'replyOutcome',
      'com.alibaba.compileflow.durable.api.wait.WaitOutcome'
    )
    await addProcessVariable(page, 'replyTime', 'java.time.Instant')
    await addNode(page, modelType === 'tbbpm' ? '等待任务' : '接收任务')
    const pane = await openSpecificProperties(page, modelType)
    if (modelType === 'bpmn') {
      const message = pane.getByRole('combobox', { name: /消息 ID/ })
      await message.fill('acknowledged')
      await message.press('Tab')
    }
    await selectOption(pane, '等待截止方式', /^相对超时$/)
    await pane.getByRole('textbox', { name: '相对超时', exact: true }).fill('PT30S')
    await pane.getByRole('button', { name: '添加回调字段' }).click()
    await pane.getByRole('textbox', { name: '回调字段', exact: true }).fill('receipt')
    await selectOption(pane, '流程变量', /^reply$/)
    const resolutionTime = pane.getByRole('combobox', { name: '等待判定时间变量' })
    await resolutionTime.click()
    await resolutionTime.press('Enter')
    await expect(pane.getByRole('note')).toContainText('超时时不写入回调字段，目标变量保留原值')
    await expect(pane.getByRole('note')).toContainText('COMPLETED 分支读取')

    await page.getByRole('button', { name: /^保存/ }).click()
    await expect(page.getByRole('button', { name: '已保存', exact: true })).toBeVisible()
    await page.reload()
    const savedWait = page.locator('.x6-node')
    await expect(savedWait).toHaveCount(1, { timeout: TIMEOUT })
    await savedWait.click()
    const restoredPane = await openSpecificProperties(page, modelType)
    await expect(restoredPane.getByRole('note')).toContainText(
      '超时时不写入回调字段，目标变量保留原值'
    )
    await expect(restoredPane.getByRole('note')).toContainText('COMPLETED 分支读取')
    await expect(restoredPane.getByRole('textbox', { name: '回调字段', exact: true })).toHaveValue(
      'receipt'
    )

    const prefix = modelType === 'bpmn' ? 'cf:' : ''
    const withoutOutcome = await exportDesignerXml(page)
    expect(withoutOutcome).toContain(`${prefix}timeout="PT30S"`)
    expect(withoutOutcome).toContain(`<${prefix}output source="receipt" target="reply"`)
    expect(withoutOutcome).not.toContain('outcomeVariable=')
    expect(withoutOutcome).toContain(`${prefix}resolvedAtVariable="replyTime"`)

    const outcome = restoredPane.getByRole('combobox', { name: '等待结果变量' })
    await outcome.click()
    await outcome.press('Enter')
    await expect(restoredPane.getByRole('note')).toHaveCount(0)
    const withResult = await exportDesignerXml(page)
    expect(withResult).toContain(`${prefix}outcomeVariable="replyOutcome"`)
    expect(withResult).toContain(`${prefix}resolvedAtVariable="replyTime"`)
  })
}

test.describe('structured container ownership', () => {
  // Container edits and the 60s XML editor load share one complete journey budget.
  test.describe.configure({ timeout: 120_000 })

  for (const containerCase of CONTAINER_CASES) {
    test(`${containerCase.modelType} ${containerCase.outerLabel}: assign, release and reject cycles`, async ({
      page,
    }) => {
      await gotoDesigner(page, containerCase.modelType)
      const innerTag =
        containerCase.innerLabel === '条件循环'
          ? 'while'
          : containerCase.innerLabel === '集合遍历'
            ? 'foreach'
            : 'subBpm'
      await importXml(
        page,
        containerCase.modelType,
        containerCase.modelType === 'bpmn'
          ? NESTED_BPMN
          : tbbpmContainerXml(containerCase.outerTag, innerTag)
      )

      await selectCanvasNode(page, 'Outer scope')
      let pane = await openSpecificProperties(page, containerCase.modelType)
      let children = pane.getByRole('combobox', { name: containerCase.childField })
      await children.click()
      let innerOption = page
        .locator('.ant-select-dropdown:visible .ant-select-item-option-content')
        .filter({ hasText: /^Inner scope \(/ })
      await innerOption.click()
      await expect(
        pane.locator('.ant-select-selection-item-content').filter({ hasText: /^Inner scope \(/ })
      ).toHaveCount(0)
      innerOption = page
        .locator('.ant-select-dropdown:visible .ant-select-item-option-content')
        .filter({ hasText: /^Inner scope \(/ })
      await expect(innerOption).toBeVisible()
      await innerOption.click()
      await expect(
        pane.locator('.ant-select-selection-item-content').filter({ hasText: /^Inner scope \(/ })
      ).toHaveCount(1)
      await page.keyboard.press('Escape')

      await selectCanvasNode(page, 'Inner scope')
      pane = await openSpecificProperties(page, containerCase.modelType)
      children = pane.getByRole('combobox', { name: containerCase.innerChildField })
      await children.click()
      const options = page.locator('.ant-select-dropdown:visible .ant-select-item-option-content')
      await expect(options.filter({ hasText: /^Outer scope \(/ })).toHaveCount(0)
      await expect(options.filter({ hasText: /^Inner scope \(/ })).toHaveCount(0)
      await page.keyboard.press('Escape')

      const xml = await exportDesignerXml(page)
      const outerStart = xml.indexOf(`name="Outer scope"`)
      const innerStart = xml.indexOf(`name="Inner scope"`)
      const outerEnd = xml.indexOf(`</${containerCase.outerTag}>`, outerStart)
      expect(outerStart).toBeGreaterThan(-1)
      expect(innerStart).toBeGreaterThan(outerStart)
      expect(outerEnd).toBeGreaterThan(innerStart)
    })
  }
})
