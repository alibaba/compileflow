import { expect, type Locator, type Page, test } from '@playwright/test'

import { assertNoPageErrors, exportDesignerXml, trackErrors } from './journey-helpers'
import { expectTaskScriptSource, replaceMonacoText } from './monaco-test-helpers'

type Model = 'tbbpm' | 'bpmn'
type XmlElement = {
  name: string
  attributes: Record<string, string>
  text: string
  children: XmlElement[]
}

const TIMEOUT = 25_000
const TASK_NAME = 'Reviewed task & "quoted"'
const DOCUMENTATION = 'First line & <details>\nSecond line "quoted"'
const VARIABLES = [
  ['payload', 'java.lang.String', 'param'],
  ['resultValue', 'java.lang.String', 'return'],
  ['items', 'java.util.List', 'param'],
  ['results', 'java.util.List', 'return'],
  ['itemResult', 'java.lang.String', 'inner'],
  ['remaining', 'java.lang.Integer', 'param'],
  ['delay', 'java.time.Duration', 'param'],
  ['deadline', 'java.time.Instant', 'param'],
  ['waitOutcome', 'com.alibaba.compileflow.durable.api.wait.WaitOutcome', 'inner'],
  ['resolvedAt', 'java.time.Instant', 'inner'],
  ['recoveryPlan', 'com.alibaba.compileflow.durable.api.effect.EffectRecoveryPlan', 'param'],
] as const

function fixture(model: Model, task: string, messages = ''): string {
  const prefix = model === 'bpmn' ? 'cf:' : ''
  const variables = VARIABLES.map(
    ([name, type, direction]) =>
      `<${prefix}var name="${name}" dataType="${type}" inOutType="${direction}"/>`
  ).join('\n')
  if (model === 'tbbpm') {
    return `<bpm code="property.delivery" name="Property delivery">
      ${variables}<start id="start"><transition to="task"/></start>
      ${task}<end id="end"/>
    </bpm>`
  }
  return `<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
      xmlns:cf="http://www.compileflow.org"
      xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
      targetNamespace="urn:compileflow:property-delivery">
    ${messages}
    <bpmn:process id="property.delivery" name="Property delivery" isExecutable="true">
      <bpmn:extensionElements>${variables}</bpmn:extensionElements>
      <bpmn:startEvent id="start"/>${task}<bpmn:endEvent id="end"/>
      <bpmn:sequenceFlow id="enter" sourceRef="start" targetRef="task"/>
      <bpmn:sequenceFlow id="leave" sourceRef="task" targetRef="end"/>
    </bpmn:process>
  </bpmn:definitions>`
}

function actionTask(model: Model, script = false, policy = ''): string {
  if (model === 'tbbpm') {
    return `<${script ? 'scriptTask' : 'autoTask'} id="task" name="Property task">
      <action type="${script ? 'script' : 'class'}" ${script ? 'language="java"' : 'class="example.Initial"'}>
        ${script ? '<code>value = 1;</code>' : ''}${policy}
      </action><transition to="end"/>
    </${script ? 'scriptTask' : 'autoTask'}>`
  }
  if (script) {
    return `<bpmn:scriptTask id="task" name="Property task" scriptFormat="java">
      <bpmn:script>value = 1;</bpmn:script>
      ${policy ? `<bpmn:extensionElements>${policy}</bpmn:extensionElements>` : ''}
    </bpmn:scriptTask>`
  }
  return `<bpmn:serviceTask id="task" name="Property task"><bpmn:extensionElements>
    <cf:action type="class" class="example.Initial">${policy}</cf:action>
  </bpmn:extensionElements></bpmn:serviceTask>`
}

async function pasteXmlSource(page: Page, value: string): Promise<void> {
  await replaceMonacoText(page.locator('.xml-code-editor-panel .monaco-editor'), value)
}

function panel(page: Page, model: Model) {
  return page.locator(`.${model}-designer-right-sider`)
}

async function selectTask(page: Page, model: Model, verifyGeneral = false) {
  await page.getByTestId('designer-tab-visual').click()
  await page.getByRole('button', { name: '搜索节点（Ctrl+F）' }).click()
  const search = page.getByRole('dialog').filter({ hasText: '搜索节点' })
  await search.getByRole('searchbox', { name: '搜索节点' }).fill('task')
  // Scope matches can include descendants of the target task. Select its exact
  // canonical ID rather than matching the entire row's display text.
  await search
    .locator('.node-search-result-item')
    .filter({ has: page.locator('.node-search-meta-code').filter({ hasText: /^task$/ }) })
    .click()
  const properties = panel(page, model)
  await properties.getByRole('tab', { name: '通用', exact: true }).click()
  if (verifyGeneral) {
    await expect(properties.getByRole('textbox', { name: '节点名称', exact: true })).toHaveValue(
      TASK_NAME
    )
    await expect(properties.getByRole('textbox', { name: '节点说明', exact: true })).toHaveValue(
      DOCUMENTATION
    )
    await expect(properties.getByRole('textbox', { name: '节点 ID', exact: true })).toBeDisabled()
    await expect(properties.getByRole('textbox', { name: '节点类型', exact: true })).toBeDisabled()
  }
  await properties.locator('.ant-tabs-tab').nth(1).click()
  return properties.getByRole('tabpanel')
}

async function openFixture(page: Page, model: Model, xml: string) {
  await page.goto(`/build/designer?modelType=${model}&source=new`)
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
    name: `properties.${model === 'tbbpm' ? 'bpm' : 'bpmn'}`,
    mimeType: 'application/xml',
    buffer: Buffer.from(xml),
  })
  await expect(page.locator('.ant-message-notice').filter({ hasText: 'XML 已导入' })).toBeVisible({
    timeout: TIMEOUT,
  })
  await selectTask(page, model)
  const properties = panel(page, model)
  await properties.getByRole('tab', { name: '通用', exact: true }).click()
  await properties.getByRole('textbox', { name: '节点名称', exact: true }).fill(TASK_NAME)
  await properties.getByRole('textbox', { name: '节点说明', exact: true }).fill(DOCUMENTATION)
  await properties.locator('.ant-tabs-tab').nth(1).click()
  return properties.getByRole('tabpanel')
}

async function selectOption(scope: Locator, label: string, option: string | RegExp, index = 0) {
  const input = scope.getByRole('combobox', { name: label, exact: true }).nth(index)
  await input.click()
  const listId = await input.getAttribute('aria-controls')
  expect(listId).toBeTruthy()
  const dropdown = scope
    .page()
    .locator('.ant-select-dropdown')
    .filter({
      has: scope.page().locator(`[id="${listId}"]`),
    })
  await expect(dropdown).toBeVisible()
  await expect(dropdown).not.toHaveClass(/ant-slide-up-(?:appear|enter)/)
  const choices = dropdown.locator('.ant-select-item-option-content')
  const match =
    typeof option === 'string'
      ? new RegExp(`^${option.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}$`)
      : option
  await choices.filter({ hasText: match }).click()
  await expect(dropdown).toBeHidden()
}

async function clearSelect(scope: Locator, label: string) {
  const control = scope
    .getByRole('combobox', { name: label, exact: true })
    .locator(
      'xpath=ancestor::*[contains(concat(" ", normalize-space(@class), " "), " ant-select ")][1]'
    )
  await control.hover()
  await control.locator('.ant-select-clear').click()
}

async function expectSelected(scope: Locator, label: string, value: string, index = 0) {
  const control = scope
    .getByRole('combobox', { name: label, exact: true })
    .nth(index)
    .locator(
      'xpath=ancestor::*[contains(concat(" ", normalize-space(@class), " "), " ant-select ")][1]'
    )
  await expect(control).toContainText(value, { timeout: TIMEOUT })
}

async function fillScript(scope: Locator, value: string, index = 0) {
  const editor = scope.locator('.monaco-editor').nth(index)
  await replaceMonacoText(editor, value)
  await expect(editor.locator('.view-lines')).toContainText(value)
}

async function xmlElement(page: Page, xml: string, id = 'task'): Promise<XmlElement> {
  return page.evaluate(
    ({ xml, id }) => {
      const document = new DOMParser().parseFromString(xml, 'application/xml')
      if (document.querySelector('parsererror')) throw new Error('Export was not valid XML')
      const root = [...document.getElementsByTagName('*')].find(
        (element) => element.getAttribute('id') === id
      )
      if (!root) throw new Error(`XML element ${id} is missing`)
      const read = (element: Element): XmlElement => ({
        name: element.localName,
        attributes: Object.fromEntries(
          [...element.attributes].map((attribute) => [attribute.localName, attribute.value])
        ),
        text: element.textContent ?? '',
        children: [...element.children].map(read),
      })
      return read(root)
    },
    { xml, id }
  )
}

function descendants(element: XmlElement, name: string): XmlElement[] {
  return element.children.flatMap((child) => [
    ...(child.name === name ? [child] : []),
    ...descendants(child, name),
  ])
}

async function roundTrip(page: Page, model: Model) {
  const before = await exportDesignerXml(page)
  const save = page.getByRole('button', { name: /^(?:保存(?:\s*\*)?|已保存)$/ })
  if (await save.isEnabled()) await save.click()
  await expect(page.getByRole('button', { name: '已保存', exact: true })).toBeVisible({
    timeout: TIMEOUT,
  })
  await page.reload()
  await expect(page.locator('.x6-graph')).toBeVisible({ timeout: TIMEOUT })
  const after = await exportDesignerXml(page)
  expect(after).toBe(before)
  const task = await xmlElement(page, after)
  expect(task.attributes.name).toBe(TASK_NAME)
  if (model === 'tbbpm') expect(task.attributes.description).toBe(DOCUMENTATION)
  else expect(descendants(task, 'documentation')[0]?.text).toBe(DOCUMENTATION)
  const pane = await selectTask(page, model, true)
  return { pane, xml: after, task }
}

async function addMapping(pane: Locator, adapter = false) {
  const count = await pane.locator('.action-mapping-card').count()
  const add = pane.getByRole('button', { name: /添\s*加/ })
  await (adapter ? add.last() : add.first()).click()
  await expect(pane.locator('.action-mapping-card')).toHaveCount(count + 1)
  return pane.locator('.action-mapping-card').last()
}

async function expectSavedInvocationPolicy(
  page: Page,
  model: Model,
  script: boolean,
  saved: Awaited<ReturnType<typeof roundTrip>>
) {
  if (script) await expectTaskScriptSource(page, saved.xml, 'resultValue = payload;', 'task')
  const savedAction = script && model === 'bpmn' ? saved.task : descendants(saved.task, 'action')[0]
  expect(savedAction.attributes.execution).toBe('replayable')
  if (script) {
    expect(savedAction.attributes[model === 'bpmn' ? 'scriptFormat' : 'language']).toBe('mvel')
  } else {
    expect(savedAction.attributes).toMatchObject({
      type: 'bean',
      bean: 'deliveryService',
      class: 'example.DeliveryService',
      method: 'deliver',
    })
  }
  const policy = descendants(saved.task, 'invocationPolicy')[0]
  expect(policy.attributes).toMatchObject({
    timeout: 'PT20S',
    maxAttempts: '3',
    retryOn: 'transient',
    onFailure: 'continue',
    attemptTimeout: 'PT4S',
    initialBackoff: 'PT1S',
    backoffMultiplier: '2.5',
    maxBackoff: 'PT5S',
    jitter: 'none',
  })
  expect(descendants(saved.task, 'input').map((input) => input.attributes.target)).toEqual(
    script ? ['firstArg', 'secondArg'] : ['secondArg', 'firstArg']
  )
  expect(
    descendants(saved.task, 'input').find((input) => input.attributes.target === 'secondArg')
      ?.attributes
  ).toMatchObject({ value: '007', dataType: 'java.lang.Integer' })
  expect(descendants(saved.task, 'output')[0].attributes).toMatchObject({
    target: 'resultValue',
    dataType: 'java.lang.String',
  })
}

function registerImportedJoinDefaultTests() {
  for (const kind of ['exclusive', 'inclusive'] as const) {
    test(`BPMN ${kind}: an imported join default can be inspected, repaired and cleared`, async ({
      page,
    }) => {
      const errors = trackErrors(page)
      const body = `<bpmn:${kind}Gateway id="task" name="Property task" default="missing"/>
        <bpmn:startEvent id="secondStart"/>
        <bpmn:sequenceFlow id="secondEnter" sourceRef="secondStart" targetRef="task"/>`
      let pane = await openFixture(page, 'bpmn', fixture('bpmn', body))
      await expectSelected(pane, '默认分支', 'missing')
      await selectOption(pane, '默认分支', /^leave -> end$/)
      let saved = await roundTrip(page, 'bpmn')
      pane = saved.pane
      expect(saved.task.attributes.default).toBe('leave')
      await expectSelected(pane, '默认分支', 'leave -> end')

      await clearSelect(pane, '默认分支')
      saved = await roundTrip(page, 'bpmn')
      expect(saved.task.attributes).not.toHaveProperty('default')
      await expect(saved.pane.getByRole('combobox', { name: '默认分支' })).toHaveCount(0)
      await expect(
        saved.pane.getByText('汇合网关无需配置路由条件。', { exact: true })
      ).toBeVisible()
      await assertNoPageErrors(errors)
    })
  }
}

test.describe('property delivery: authored values survive real browser persistence', () => {
  test.describe.configure({ timeout: 180_000 })
  test.use({ actionTimeout: 15_000 })

  for (const model of ['tbbpm', 'bpmn'] as const) {
    test(`${model} script edits preserve mixed XML line endings`, async ({ page }) => {
      const original = 'int x = 0;\r\n// before\r// after\nx++;'
      const script = actionTask(model, true).replace(
        'value = 1;',
        original.replace(/\r/g, '&#13;').replace(/\n/g, '&#10;')
      )
      const pane = await openFixture(page, model, fixture(model, script))
      await expectTaskScriptSource(page, await exportDesignerXml(page), original, 'task')
      const line = pane.locator('.monaco-editor .view-lines .view-line').nth(1)
      await line.click()
      await page.keyboard.press('End')
      const modifier = await page.evaluate(() =>
        navigator.userAgent.includes('Macintosh') ? 'Meta' : 'Control'
      )
      await page.keyboard.press('Delete')
      await expect(line).toContainText('before// after')
      await page.keyboard.press(`${modifier}+Z`)
      await expect(line).not.toContainText('after')
      await page.keyboard.press(`${modifier}+Shift+Z`)
      await expect(line).toContainText('before// after')
      await page.keyboard.press(`${modifier}+Z`)
      await expect(line).not.toContainText('after')
      await page.keyboard.press('End')
      await page.keyboard.insertText('!')
      const expected = original.replace('before', 'before!')
      const saved = await roundTrip(page, model)
      await expectTaskScriptSource(page, saved.xml, expected, 'task')
    })

    for (const script of [false, true]) {
      test(`${model} ${script ? 'script' : 'service'} invocation policy and mapping fields`, async ({
        page,
      }) => {
        const errors = trackErrors(page)
        let pane = await openFixture(page, model, fixture(model, actionTask(model, script)))
        if (script) {
          await pane.getByRole('combobox', { name: '语言', exact: true }).fill('mvel')
          await fillScript(pane, 'resultValue = payload;')
        } else {
          await selectOption(pane, '动作类型', 'Bean')
          await pane
            .getByRole('textbox', { name: 'Bean 名称', exact: true })
            .fill('deliveryService')
          await pane
            .getByRole('textbox', { name: 'Java 类名', exact: true })
            .fill('example.DeliveryService')
          await pane.getByRole('textbox', { name: '方法名（可选）', exact: true }).fill('deliver')
        }
        await selectOption(pane, '执行语义', '确定性重放（replayable）')
        await pane.getByRole('switch', { name: '启用调用策略', exact: true }).click()
        await pane.getByRole('textbox', { name: '调用总超时', exact: true }).fill('PT20S')
        await pane.getByRole('spinbutton', { name: '最大调用次数', exact: true }).fill('3')
        await pane.getByRole('combobox', { name: '重试条件', exact: true }).fill('transient')
        await pane.getByRole('combobox', { name: '失败处理', exact: true }).fill('continue')
        await pane.getByText('高级超时与重试配置', { exact: true }).click()
        await pane.getByRole('textbox', { name: '单次尝试超时', exact: true }).fill('PT4S')
        await pane.getByRole('textbox', { name: '初始退避', exact: true }).fill('PT1S')
        await pane.getByRole('spinbutton', { name: '退避倍数', exact: true }).fill('2.5')
        await pane.getByRole('textbox', { name: '最大退避', exact: true }).fill('PT5S')
        await selectOption(pane, '重试抖动', '不使用抖动')

        const nameLabel = script ? '局部变量名' : '方法形参名'
        let mapping = await addMapping(pane)
        await mapping.getByRole('textbox', { name: nameLabel, exact: true }).fill('firstArg')
        await mapping.getByRole('textbox', { name: '本流程表达式', exact: true }).fill('payload')
        mapping = await addMapping(pane)
        await mapping.getByRole('textbox', { name: nameLabel, exact: true }).fill('secondArg')
        await selectOption(mapping, '参数值来源', '固定值')
        const emptyLiteralXml = await exportDesignerXml(page)
        const emptyLiteral = await xmlElement(page, emptyLiteralXml)
        if (script)
          await expectTaskScriptSource(page, emptyLiteralXml, 'resultValue = payload;', 'task')
        expect(
          descendants(emptyLiteral, 'input').find(
            (input) => input.attributes.target === 'secondArg'
          )?.attributes.value
        ).toBe('')
        await mapping
          .getByRole('textbox', { name: 'Java 类型', exact: true })
          .fill('java.lang.Integer')
        await mapping.getByRole('textbox', { name: '字面量', exact: true }).fill('007')
        if (!script) {
          await mapping.getByRole('button', { name: '提前对此输入求值', exact: true }).click()
          await pane
            .locator('.action-mapping-card')
            .first()
            .getByRole('button', { name: '延后对此输入求值', exact: true })
            .click()
          await pane
            .locator('.action-mapping-card')
            .nth(1)
            .getByRole('button', { name: '提前对此输入求值', exact: true })
            .click()
        }
        mapping = await addMapping(pane)
        await selectOption(mapping, '方向', '写回 (output)')
        await selectOption(mapping, '写入本流程变量', 'resultValue')
        await expect(mapping.getByRole('textbox', { name: '局部变量名', exact: true })).toHaveCount(
          0
        )
        await expect(
          mapping.getByRole('combobox', { name: '参数值来源', exact: true })
        ).toHaveCount(0)

        const saved = await roundTrip(page, model)
        pane = saved.pane
        await expectSavedInvocationPolicy(page, model, script, saved)
        await expect(pane.getByRole('textbox', { name: '单次尝试超时', exact: true })).toHaveValue(
          'PT4S'
        )
        await expect(pane.getByRole('spinbutton', { name: '退避倍数', exact: true })).toHaveValue(
          '2.5'
        )
        await expectSelected(pane, '重试抖动', '不使用抖动')
        await pane.getByRole('textbox', { name: '单次尝试超时', exact: true }).fill('')
        await selectOption(pane, '重试抖动', '全抖动（推荐）')
        const clearedXml = await exportDesignerXml(page)
        let cleared = await xmlElement(page, clearedXml)
        if (script) await expectTaskScriptSource(page, clearedXml, 'resultValue = payload;', 'task')
        expect(descendants(cleared, 'invocationPolicy')[0].attributes).not.toHaveProperty(
          'attemptTimeout'
        )
        expect(descendants(cleared, 'invocationPolicy')[0].attributes).not.toHaveProperty('jitter')
        await pane.getByRole('switch', { name: '启用调用策略', exact: true }).click()
        await clearSelect(pane, '执行语义')
        await pane.getByRole('button', { name: '删除 3', exact: true }).click()
        if (!script) await selectOption(pane, '动作类型', 'Java 类方法')
        const clearedSaved = await roundTrip(page, model)
        cleared = clearedSaved.task
        if (script)
          await expectTaskScriptSource(page, clearedSaved.xml, 'resultValue = payload;', 'task')
        expect(descendants(cleared, 'invocationPolicy')).toEqual([])
        expect(descendants(cleared, 'output')).toEqual([])
        const action = script && model === 'bpmn' ? cleared : descendants(cleared, 'action')[0]
        expect(action.attributes).not.toHaveProperty('execution')
        if (!script) expect(action.attributes).not.toHaveProperty('bean')
        await assertNoPageErrors(errors)
      })

      test(`${model} ${script ? 'script' : 'service'} effect recovery, reconcile and dynamic plan`, async ({
        page,
      }) => {
        const errors = trackErrors(page)
        let pane = await openFixture(page, model, fixture(model, actionTask(model, script)))
        await selectOption(pane, '执行语义', '持久化外部操作（effect）')
        let input = await addMapping(pane)
        await input
          .getByRole('textbox', { name: script ? '局部变量名' : '方法形参名', exact: true })
          .fill('requestId')
        await selectOption(input, '参数值来源', '引擎生成的请求标识')
        await pane.getByRole('switch', { name: '配置操作恢复策略', exact: true }).click()
        await selectOption(pane, '恢复策略', '重试')
        await pane
          .getByRole('spinbutton', { name: '最大调度次数（含首次）', exact: true })
          .fill('4')
        await pane.getByRole('textbox', { name: '恢复延迟', exact: true }).fill('PT2S')
        await pane.getByRole('textbox', { name: '最长恢复时长', exact: true }).fill('PT1H')
        let saved = await roundTrip(page, model)
        pane = saved.pane
        const mappingParents =
          script && model === 'bpmn'
            ? saved.task.children.filter((child) => child.name === 'extensionElements')
            : descendants(saved.task, 'action')
        expect(mappingParents).toHaveLength(1)
        const generatedInputs = mappingParents[0].children.filter((child) => child.name === 'input')
        expect(generatedInputs).toHaveLength(1)
        expect(generatedInputs[0].attributes).toEqual({
          metadata: 'effectId',
          target: 'requestId',
          dataType: 'java.lang.String',
        })
        expect(descendants(saved.task, 'effectPolicy')[0].attributes).toMatchObject({
          recovery: 'retry',
          maxAttempts: '4',
          recoveryDelay: 'PT2S',
          maxRecoveryDuration: 'PT1H',
        })
        await selectOption(pane, '恢复策略', '核实结果')
        await pane
          .getByRole('spinbutton', { name: '最大调度次数（含首次）', exact: true })
          .fill('2')
        await pane.getByRole('spinbutton', { name: '最大核实次数', exact: true }).fill('7')
        await pane.getByRole('textbox', { name: '恢复延迟', exact: true }).fill('PT3S')
        await pane.getByRole('textbox', { name: '最长恢复时长', exact: true }).fill('PT2H')
        await pane
          .getByRole('textbox', { name: 'Bean 名称', exact: true })
          .last()
          .fill('reconciler')
        await pane
          .getByRole('textbox', { name: 'Java 类名', exact: true })
          .last()
          .fill('example.Reconciler')
        await pane
          .getByRole('textbox', { name: '方法名（可选）', exact: true })
          .last()
          .fill('lookup')
        input = await addMapping(pane, true)
        await input.getByRole('textbox', { name: '原请求字段', exact: true }).fill('requestId')
        await input.getByRole('textbox', { name: '方法形参名', exact: true }).fill('lookupId')
        input = await addMapping(pane, true)
        await selectOption(input, '参数值来源', '引擎生成的请求标识')
        await input.getByRole('textbox', { name: '方法形参名', exact: true }).fill('effectId')
        await input
          .getByRole('textbox', { name: 'Java 类型', exact: true })
          .fill('java.lang.String')
        saved = await roundTrip(page, model)
        pane = saved.pane
        let policy = descendants(saved.task, 'effectPolicy')[0]
        expect(policy.attributes).toMatchObject({
          recovery: 'reconcile',
          maxAttempts: '2',
          maxReconcileAttempts: '7',
          recoveryDelay: 'PT3S',
          maxRecoveryDuration: 'PT2H',
        })
        expect(descendants(policy, 'reconcileAction')[0].attributes).toMatchObject({
          type: 'bean',
          bean: 'reconciler',
          class: 'example.Reconciler',
          method: 'lookup',
        })
        expect(descendants(policy, 'input').map((element) => element.attributes)).toEqual([
          { source: 'requestId', target: 'lookupId', dataType: 'java.lang.String' },
          { metadata: 'effectId', target: 'effectId', dataType: 'java.lang.String' },
        ])
        await expect(
          pane.getByRole('spinbutton', { name: '最大核实次数', exact: true })
        ).toHaveValue('7')
        await pane.getByRole('button', { name: '删除 2', exact: true }).click()
        expect(
          descendants(
            descendants(
              await xmlElement(page, await exportDesignerXml(page)),
              'reconcileAction'
            )[0],
            'input'
          )
        ).toHaveLength(1)
        await selectOption(pane, '恢复策略来源', '流程变量')
        await selectOption(pane, '恢复计划变量', 'recoveryPlan')
        saved = await roundTrip(page, model)
        pane = saved.pane
        policy = descendants(saved.task, 'effectPolicy')[0]
        expect(policy.attributes).toEqual({ recoveryPlanVariable: 'recoveryPlan' })
        expect(descendants(policy, 'reconcileAction')).toHaveLength(1)
        await expectSelected(pane, '恢复计划变量', 'recoveryPlan')
        await pane.getByRole('switch', { name: '配置核实动作', exact: true }).click()
        expect(
          descendants(await xmlElement(page, await exportDesignerXml(page)), 'reconcileAction')
        ).toEqual([])
        await pane.getByRole('switch', { name: '配置核实动作', exact: true }).click()
        const adapterTypeIndex =
          (await pane.getByRole('combobox', { name: '动作类型', exact: true }).count()) - 1
        await selectOption(pane, '动作类型', 'Java 类方法', adapterTypeIndex)
        await pane
          .getByRole('textbox', { name: 'Java 类名', exact: true })
          .last()
          .fill('example.Lookup')
        await pane
          .getByRole('textbox', { name: '方法名（可选）', exact: true })
          .last()
          .fill('resolve')
        let adapter = descendants(
          await xmlElement(page, await exportDesignerXml(page)),
          'reconcileAction'
        )[0]
        expect(adapter.attributes).toMatchObject({
          type: 'class',
          class: 'example.Lookup',
          method: 'resolve',
        })
        expect(adapter.attributes).not.toHaveProperty('bean')
        await selectOption(pane, '动作类型', '内联脚本', adapterTypeIndex)
        await pane.getByRole('combobox', { name: '语言', exact: true }).last().fill('qlexpress')
        await fillScript(pane, 'return null;', (await pane.locator('.monaco-editor').count()) - 1)
        saved = await roundTrip(page, model)
        pane = saved.pane
        adapter = descendants(saved.task, 'reconcileAction')[0]
        expect(adapter.attributes).toMatchObject({ type: 'script', language: 'qlexpress' })
        expect(descendants(adapter, 'code')[0].text).toBe('return null;')
        for (const key of ['bean', 'class', 'method'])
          expect(adapter.attributes).not.toHaveProperty(key)
        await selectOption(pane, '恢复策略来源', '静态配置')
        await expect(
          pane.getByText('部分配置不适用于当前恢复策略。请选择适用的策略，或移除冲突配置。')
        ).toBeVisible()
        await pane.getByRole('button', { name: '移除不适用的配置', exact: true }).click()
        policy = descendants((await roundTrip(page, model)).task, 'effectPolicy')[0]
        expect(policy.attributes).toEqual({ recovery: 'manual' })
        expect(descendants(policy, 'reconcileAction')).toEqual([])
        await assertNoPageErrors(errors)
      })
    }
  }

  for (const model of ['tbbpm', 'bpmn'] as const) {
    test(`${model} imported recovery conflicts and invalid variable remain repairable`, async ({
      page,
    }) => {
      const prefix = model === 'bpmn' ? 'cf:' : ''
      const policy = `<${prefix}effectPolicy recoveryPlanVariable="payload" recovery="retry" maxAttempts="2" recoveryDelay="PT1S"/>`
      const body = actionTask(model, false, policy).replace(
        `${prefix}action type="class"`,
        `${prefix}action type="class" execution="effect"`
      )
      let pane = await openFixture(page, model, fixture(model, body))
      await expect(
        pane
          .locator('.ant-form-item-explain-error')
          .filter({ hasText: /^请选择一种来源，修正冲突的配置。$/ })
      ).toBeVisible()
      await selectOption(pane, '恢复策略来源', '流程变量')
      await expect(
        pane.getByText(
          '请选择当前作用域内声明为 EffectRecoveryPlan 的变量。已有非法值会保留，直到你选择有效变量。'
        )
      ).toBeVisible()
      const invalid = descendants(
        await xmlElement(page, await exportDesignerXml(page)),
        'effectPolicy'
      )[0]
      expect(invalid.attributes.recoveryPlanVariable).toBe('payload')
      expect(invalid.attributes).not.toHaveProperty('recovery')
      await selectOption(pane, '恢复计划变量', 'recoveryPlan')
      const saved = await roundTrip(page, model)
      pane = saved.pane
      expect(descendants(saved.task, 'effectPolicy')[0].attributes).toEqual({
        recoveryPlanVariable: 'recoveryPlan',
      })
      await pane.getByRole('switch', { name: '配置操作恢复策略', exact: true }).click()
      expect(descendants((await roundTrip(page, model)).task, 'effectPolicy')).toEqual([])
    })
  }

  const BPMN_LOOP_TASKS = [
    ['serviceTask', actionTask('bpmn')],
    ['scriptTask', actionTask('bpmn', true)],
    ['receiveTask', '<bpmn:receiveTask id="task" name="Property task" messageRef="receipt"/>'],
    [
      'callActivity',
      '<bpmn:callActivity id="task" name="Property task" calledElement="child.flow" cf:version="1"/>',
    ],
    [
      'subProcess',
      '<bpmn:subProcess id="task" name="Property task"><bpmn:startEvent id="innerStart"/><bpmn:endEvent id="innerEnd"/><bpmn:sequenceFlow id="innerFlow" sourceRef="innerStart" targetRef="innerEnd"/></bpmn:subProcess>',
    ],
  ] as const
  for (const [kind, body] of BPMN_LOOP_TASKS) {
    test(`BPMN ${kind}: every multi-instance and standard-loop property`, async ({ page }) => {
      const errors = trackErrors(page)
      let pane = await openFixture(
        page,
        'bpmn',
        fixture('bpmn', body, '<bpmn:message id="receipt" name="receipt.ready"/>')
      )
      await selectOption(pane, '循环模式', '多实例')
      await pane.getByRole('combobox', { name: '集合变量名', exact: true }).fill('items')
      await selectOption(pane, '迭代方式', '并行执行')
      await pane.getByRole('textbox', { name: '元素变量名', exact: true }).fill('entry')
      await pane.getByRole('combobox', { name: '元素类型', exact: true }).fill('java.lang.String')
      await pane.getByRole('textbox', { name: '索引变量名', exact: true }).fill('position')
      await selectOption(pane, '输出目标', /^results \(/)
      await selectOption(pane, '输出来源', /^itemResult \(/)
      let saved = await roundTrip(page, 'bpmn')
      pane = saved.pane
      expect(
        descendants(saved.task, 'multiInstanceLoopCharacteristics')[0].attributes
      ).toMatchObject({
        isSequential: 'false',
        collection: 'items',
        item: 'entry',
        itemType: 'java.lang.String',
        index: 'position',
        target: 'results',
        source: 'itemResult',
      })
      await expect(pane.getByRole('textbox', { name: '元素变量名', exact: true })).toHaveValue(
        'entry'
      )
      await expectSelected(pane, '迭代方式', '并行执行')
      await clearSelect(pane, '输出目标')
      await clearSelect(pane, '输出来源')
      await pane.getByRole('textbox', { name: '索引变量名', exact: true }).fill('')
      await selectOption(pane, '迭代方式', '顺序执行')
      const cleared = descendants(
        await xmlElement(page, await exportDesignerXml(page)),
        'multiInstanceLoopCharacteristics'
      )[0]
      expect(cleared.attributes.isSequential).toBe('true')
      for (const key of ['index', 'target', 'source'])
        expect(cleared.attributes).not.toHaveProperty(key)
      await selectOption(pane, '循环模式', '标准 while/do-while 循环')
      await pane.getByRole('switch', { name: '首次迭代前判断', exact: true }).click()
      await pane.getByRole('textbox', { name: '循环条件表达式', exact: true }).fill('remaining > 0')
      await pane.getByRole('spinbutton', { name: '最大迭代次数', exact: true }).fill('5')
      saved = await roundTrip(page, 'bpmn')
      pane = saved.pane
      const standard = descendants(saved.task, 'standardLoopCharacteristics')[0]
      expect(standard.attributes).toMatchObject({ testBefore: 'false', loopMaximum: '5' })
      expect(descendants(standard, 'loopCondition')[0].text).toBe('remaining > 0')
      expect(descendants(saved.task, 'multiInstanceLoopCharacteristics')).toEqual([])
      await expect(
        pane.getByRole('switch', { name: '首次迭代前判断', exact: true })
      ).not.toBeChecked()
      const condition = pane.getByRole('textbox', { name: '循环条件表达式', exact: true })
      await condition.fill('')
      await expect(condition).toHaveAttribute('aria-invalid', 'true')
      const draft = await xmlElement(page, await exportDesignerXml(page))
      expect(descendants(draft, 'loopCondition')[0].text).toBe('')
      await pane.getByRole('button', { name: '移除条件', exact: true }).click()
      await expect(condition).toHaveAttribute('aria-invalid', 'false')
      await pane.getByRole('spinbutton', { name: '最大迭代次数', exact: true }).fill('')
      const empty = descendants(
        await xmlElement(page, await exportDesignerXml(page)),
        'standardLoopCharacteristics'
      )[0]
      expect(empty.attributes).not.toHaveProperty('loopMaximum')
      expect(descendants(empty, 'loopCondition')).toEqual([])
      await selectOption(pane, '循环模式', '不循环')
      saved = await roundTrip(page, 'bpmn')
      expect(descendants(saved.task, 'standardLoopCharacteristics')).toEqual([])
      await assertNoPageErrors(errors)
    })
  }

  for (const kind of ['while', 'foreach'] as const) {
    test(`TBBPM ${kind}: full loop fields and output clearing`, async ({ page }) => {
      const attrs =
        kind === 'while'
          ? 'condition="true" maxIterations="1"'
          : 'collection="items" item="item" itemType="java.lang.String"'
      let pane = await openFixture(
        page,
        'tbbpm',
        fixture(
          'tbbpm',
          `<${kind} id="task" name="Property task" ${attrs}><transition to="end"/><start id="innerStart"><transition to="innerEnd"/></start><end id="innerEnd"/></${kind}>`
        )
      )
      if (kind === 'while') {
        await pane
          .getByRole('textbox', { name: '循环条件表达式', exact: true })
          .fill('remaining > 0')
        await pane.getByRole('spinbutton', { name: '最大迭代次数', exact: true }).fill('8')
      } else {
        await selectOption(pane, '迭代方式', '并行执行')
        await pane.getByRole('textbox', { name: '集合变量名', exact: true }).fill('items')
        await pane.getByRole('textbox', { name: '元素变量名', exact: true }).fill('entry')
        await pane.getByRole('combobox', { name: '元素类型', exact: true }).fill('java.lang.String')
        await pane.getByRole('textbox', { name: '输出目标', exact: true }).fill('results')
        await pane.getByRole('textbox', { name: '输出来源', exact: true }).fill('itemResult')
      }
      await pane.getByRole('textbox', { name: '索引变量名', exact: true }).fill('position')
      let saved = await roundTrip(page, 'tbbpm')
      pane = saved.pane
      expect(saved.task.attributes.index).toBe('position')
      if (kind === 'while')
        expect(saved.task.attributes).toMatchObject({
          condition: 'remaining > 0',
          maxIterations: '8',
        })
      else {
        expect(saved.task.attributes).toMatchObject({
          execution: 'parallel',
          collection: 'items',
          item: 'entry',
          itemType: 'java.lang.String',
        })
        expect(descendants(saved.task, 'output')[0].attributes).toEqual({
          target: 'results',
          source: 'itemResult',
        })
        await pane.getByRole('textbox', { name: '输出目标', exact: true }).fill('')
        await pane.getByRole('textbox', { name: '输出来源', exact: true }).fill('')
        await selectOption(pane, '迭代方式', '顺序执行')
      }
      await pane.getByRole('textbox', { name: '索引变量名', exact: true }).fill('')
      saved = await roundTrip(page, 'tbbpm')
      expect(saved.task.attributes).not.toHaveProperty('index')
      expect(descendants(saved.task, 'output')).toEqual([])
    })
  }

  for (const model of ['tbbpm', 'bpmn'] as const) {
    test(`${model} Wait: all deadline sources, result targets, callback delete and event edits`, async ({
      page,
    }) => {
      const body =
        model === 'tbbpm'
          ? '<waitTask id="task" name="Property task" outcomeVariable="payload" resolvedAtVariable="payload" timeout="PT1S" deadlineAt="2026-12-01T00:00:00Z"><transition to="end"/></waitTask>'
          : '<bpmn:receiveTask id="task" name="Property task" messageRef="receipt" cf:outcomeVariable="payload" cf:resolvedAtVariable="payload" cf:timeout="PT1S" cf:deadlineAt="2026-12-01T00:00:00Z"/>'
      let pane = await openFixture(
        page,
        model,
        fixture(model, body, '<bpmn:message id="receipt" name="receipt.ready"/>')
      )
      await expect(
        pane
          .locator('.ant-form-item-explain-error')
          .filter({ hasText: /^请选择一种来源，修正冲突的配置。$/ })
      ).toBeVisible()
      await expect(
        pane.getByText('请选择已声明的 WaitOutcome 类型变量。', { exact: true })
      ).toBeVisible()
      await expect(
        pane.getByText('请选择已声明的 java.time.Instant 类型变量。', { exact: true })
      ).toBeVisible()
      const invalidTargets = await xmlElement(page, await exportDesignerXml(page))
      expect(invalidTargets.attributes).toMatchObject({
        outcomeVariable: 'payload',
        resolvedAtVariable: 'payload',
      })
      await clearSelect(pane, '等待结果变量')
      await clearSelect(pane, '等待判定时间变量')
      const cases = [
        ['timeout', '相对超时', 'PT45S'],
        ['timeoutExpression', '相对超时表达式', 'delay'],
        ['deadlineAt', '绝对截止时刻（Instant）', '2026-12-01T09:00:00.123Z'],
        ['deadlineAtExpression', '绝对截止时刻表达式', 'deadline'],
      ] as const
      for (const [key, label, value] of cases) {
        await selectOption(pane, '等待截止方式', label)
        await pane.getByRole('textbox', { name: label, exact: true }).fill(value)
        const saved = await roundTrip(page, model)
        pane = saved.pane
        await expect(pane.getByRole('textbox', { name: label, exact: true })).toHaveValue(value)
        expect(saved.task.attributes[key]).toBe(value)
        for (const [other] of cases)
          if (other !== key) expect(saved.task.attributes).not.toHaveProperty(other)
      }
      if (model === 'tbbpm') {
        await pane.getByRole('switch', { name: '限定事件名称', exact: true }).click()
        await pane.getByRole('textbox', { name: '事件名称', exact: true }).fill('receipt.finished')
      } else {
        await pane
          .getByRole('combobox', { name: '消息 ID（messageRef）', exact: true })
          .fill('newReceipt')
        await pane
          .getByRole('combobox', { name: '消息 ID（messageRef）', exact: true })
          .press('Tab')
        await pane
          .getByRole('textbox', { name: '运行时事件名', exact: true })
          .fill('receipt.finished')
      }
      await selectOption(pane, '等待结果变量', 'waitOutcome')
      await selectOption(pane, '等待判定时间变量', 'resolvedAt')
      await pane.getByRole('button', { name: /添加回调字段$/ }).click()
      await pane.getByRole('textbox', { name: '回调字段', exact: true }).fill('receipt')
      await selectOption(pane, '流程变量', 'resultValue')
      let saved = await roundTrip(page, model)
      pane = saved.pane
      expect(saved.task.attributes).toMatchObject({
        outcomeVariable: 'waitOutcome',
        resolvedAtVariable: 'resolvedAt',
      })
      expect(descendants(saved.task, 'output')[0].attributes).toEqual({
        source: 'receipt',
        target: 'resultValue',
      })
      if (model === 'tbbpm') expect(saved.task.attributes.event).toBe('receipt.finished')
      else {
        expect(saved.task.attributes.messageRef).toBe('newReceipt')
        expect((await xmlElement(page, saved.xml, 'newReceipt')).attributes.name).toBe(
          'receipt.finished'
        )
      }
      await clearSelect(pane, '等待结果变量')
      await clearSelect(pane, '等待判定时间变量')
      await expect(pane.getByRole('note')).toContainText('超时时不写入回调字段')
      await pane.getByRole('button', { name: '删除回调字段', exact: true }).click()
      await selectOption(pane, '等待截止方式', '无截止时间')
      if (model === 'tbbpm')
        await pane.getByRole('switch', { name: '限定事件名称', exact: true }).click()
      saved = await roundTrip(page, model)
      for (const key of [
        'timeout',
        'timeoutExpression',
        'deadlineAt',
        'deadlineAtExpression',
        'outcomeVariable',
        'resolvedAtVariable',
        ...(model === 'tbbpm' ? ['event'] : []),
      ])
        expect(saved.task.attributes).not.toHaveProperty(key)
      expect(descendants(saved.task, 'output')).toEqual([])
    })

    test(`${model} process call: classpath/version and input/output mapping fidelity`, async ({
      page,
    }) => {
      const body =
        model === 'tbbpm'
          ? '<bpmCall id="task" name="Property task" code="child.flow" classpath="flows/old.bpm" version="old-version"><transition to="end"/></bpmCall>'
          : '<bpmn:callActivity id="task" name="Property task" calledElement="child.flow" cf:classpath="flows/old.bpmn" cf:version="old-version"/>'
      let pane = await openFixture(page, model, fixture(model, body))
      await expect(
        pane
          .locator('.ant-form-item-explain-error')
          .filter({ hasText: /^请选择一种来源，修正冲突的配置。$/ })
      ).toBeVisible()
      await selectOption(pane, '目标类型', 'Classpath')
      await pane
        .getByRole('textbox', {
          name: model === 'tbbpm' ? 'BPM 编码' : '被调用元素（calledElement）',
          exact: true,
        })
        .fill('child.delivery')
      await pane
        .getByRole('textbox', { name: 'Classpath 路径', exact: true })
        .fill(`flows/child.${model === 'tbbpm' ? 'bpm' : 'bpmn'}`)
      let input = await addMapping(pane)
      await input.getByRole('textbox', { name: '子流程入参名', exact: true }).fill('childInput')
      await input.getByRole('textbox', { name: '本流程表达式', exact: true }).fill('payload')
      input = await addMapping(pane)
      await input.getByRole('textbox', { name: '子流程入参名', exact: true }).fill('literalInput')
      await selectOption(input, '参数值来源', '固定值')
      await input.getByRole('textbox', { name: '字面量', exact: true }).fill('a & <b> "quoted"')
      input = await addMapping(pane)
      await selectOption(input, '方向', '写回 (output)')
      await input.getByRole('textbox', { name: '子流程返回值名', exact: true }).fill('childResult')
      await selectOption(input, '写入本流程变量', 'resultValue')
      await expect(input.getByRole('textbox', { name: 'Java 类型', exact: true })).toHaveCount(0)
      let saved = await roundTrip(page, model)
      pane = saved.pane
      expect(saved.task.attributes[model === 'tbbpm' ? 'code' : 'calledElement']).toBe(
        'child.delivery'
      )
      expect(saved.task.attributes.classpath).toBe(
        `flows/child.${model === 'tbbpm' ? 'bpm' : 'bpmn'}`
      )
      expect(descendants(saved.task, 'input').map((element) => element.attributes)).toEqual([
        { source: 'payload', target: 'childInput' },
        { target: 'literalInput', value: 'a & <b> "quoted"' },
      ])
      expect(descendants(saved.task, 'output')[0].attributes).toEqual({
        source: 'childResult',
        target: 'resultValue',
      })
      await selectOption(pane, '目标类型', '精确版本')
      await pane.getByRole('textbox', { name: '子流程固定版本', exact: true }).fill('2026.12.1')
      await pane.getByRole('button', { name: '删除 2', exact: true }).click()
      saved = await roundTrip(page, model)
      expect(saved.task.attributes.version).toBe('2026.12.1')
      expect(saved.task.attributes).not.toHaveProperty('classpath')
      expect(descendants(saved.task, 'input')).toHaveLength(1)
      await expect(
        saved.pane.getByRole('textbox', { name: '子流程固定版本', exact: true })
      ).toHaveValue('2026.12.1')
    })
  }

  test('TBBPM timer: duration, expression, absolute time and source conflict repair', async ({
    page,
  }) => {
    let pane = await openFixture(
      page,
      'tbbpm',
      fixture(
        'tbbpm',
        '<timerTask id="task" name="Property task" duration="PT1S" wakeAt="2026-12-01T00:00:00Z"><transition to="end"/></timerTask>'
      )
    )
    await expect(
      pane
        .locator('.ant-form-item-explain-error')
        .filter({ hasText: /^请选择一种来源，修正冲突的配置。$/ })
    ).toBeVisible()
    const cases = [
      ['duration', '固定时长', 'PT45S'],
      ['durationExpression', '时长表达式', 'delay'],
      ['wakeAt', '唤醒时刻', '2026-12-01T09:00:00.123Z'],
      ['wakeAtExpression', '唤醒时刻表达式', 'deadline'],
    ] as const
    for (const [key, label, value] of cases) {
      await selectOption(pane, '定时方式', label)
      await pane.getByRole('textbox', { name: label, exact: true }).fill(value)
      const saved = await roundTrip(page, 'tbbpm')
      pane = saved.pane
      expect(saved.task.attributes[key]).toBe(value)
      for (const [other] of cases)
        if (other !== key) expect(saved.task.attributes).not.toHaveProperty(other)
      await expect(pane.getByRole('textbox', { name: label, exact: true })).toHaveValue(value)
    }
  })

  for (const model of ['tbbpm', 'bpmn'] as const) {
    for (const inclusive of [false, true]) {
      test(`${model} ${inclusive ? 'inclusive' : 'exclusive'} routing properties persist and clear`, async ({
        page,
      }) => {
        const kind = inclusive ? 'inclusive' : 'exclusive'
        const body =
          model === 'tbbpm'
            ? `<${kind} id="task" name="Property task"><transition to="end" condition="remaining > 0"/><transition to="other" condition="remaining == 0"/></${kind}><end id="other"/>`
            : `<bpmn:${kind}Gateway id="task" name="Property task"/><bpmn:endEvent id="other"/><bpmn:sequenceFlow id="otherFlow" name="Alternate" sourceRef="task" targetRef="other"><bpmn:conditionExpression xsi:type="bpmn:tFormalExpression" language="java">remaining == 0</bpmn:conditionExpression></bpmn:sequenceFlow>`
        let pane = await openFixture(page, model, fixture(model, body))
        if (model === 'bpmn') {
          await selectOption(pane, '默认分支', /^Alternate ->/)
          let saved = await roundTrip(page, model)
          pane = saved.pane
          expect(saved.task.attributes.default).toBe('otherFlow')
          expect(
            descendants(await xmlElement(page, saved.xml, 'otherFlow'), 'conditionExpression')
          ).toEqual([])
          await clearSelect(pane, '默认分支')
          saved = await roundTrip(page, model)
          expect(saved.task.attributes).not.toHaveProperty('default')
        } else {
          const conditions = pane.getByRole('textbox', { name: /^条件表达式/ })
          await expect(conditions).toHaveCount(2)
          await conditions.nth(0).fill('remaining > 1')
          await conditions.nth(1).fill('remaining <= 1')
          const saved = await roundTrip(page, model)
          expect(
            descendants(saved.task, 'transition').map((element) => element.attributes.condition)
          ).toEqual(['remaining > 1', 'remaining <= 1'])
          await expect(saved.pane.getByRole('textbox', { name: /^条件表达式/ }).nth(1)).toHaveValue(
            'remaining <= 1'
          )
        }
      })
    }
  }

  for (const model of ['tbbpm', 'bpmn'] as const) {
    test(`${model} rejects unknown XML attributes without losing either authored document`, async ({
      page,
    }) => {
      const errors = trackErrors(page)
      await openFixture(page, model, fixture(model, actionTask(model)))
      const original = await exportDesignerXml(page)
      const unsupported = original.replace('id="task"', 'id="task" customProperty="keep-me"')
      expect(unsupported).not.toBe(original)

      await page.locator('.header-more-btn').click()
      const chooser = page.waitForEvent('filechooser')
      await page.getByText('导入 XML', { exact: true }).click()
      await (
        await chooser
      ).setFiles({
        name: `unsupported.${model === 'tbbpm' ? 'bpm' : 'bpmn'}`,
        mimeType: 'application/xml',
        buffer: Buffer.from(unsupported),
      })
      await expect(
        page.locator('.ant-message-notice').filter({ hasText: 'customProperty' })
      ).toBeVisible()
      expect(await exportDesignerXml(page)).toBe(original)
      await selectTask(page, model, true)

      await page.getByTestId('designer-tab-xml').click()
      await pasteXmlSource(page, unsupported)
      await page.getByRole('button', { name: '应用到画布', exact: true }).click()
      await expect(page.locator('.xml-code-editor-error')).toContainText('customProperty')
      expect(await exportDesignerXml(page)).toBe(unsupported)
      await page.getByTestId('designer-tab-visual').click()
      await expect(page.locator('.x6-node')).toHaveCount(3)
      await selectTask(page, model, true)
      await assertNoPageErrors(errors)
    })
  }

  registerImportedJoinDefaultTests()

  for (const kind of ['exclusive', 'inclusive', 'parallel'] as const) {
    test(`BPMN ${kind}: imported gateway direction is editable, persisted and removable`, async ({
      page,
    }) => {
      const errors = trackErrors(page)
      const body = `<bpmn:${kind}Gateway id="task" name="Property task" gatewayDirection="Converging"/>
        <bpmn:endEvent id="other"/>
        <bpmn:sequenceFlow id="otherFlow" sourceRef="task" targetRef="other"/>`
      let pane = await openFixture(page, 'bpmn', fixture('bpmn', body))
      await expectSelected(pane, '网关方向声明', '汇合（Converging）')
      await selectOption(pane, '网关方向声明', '分支（Diverging）')
      let saved = await roundTrip(page, 'bpmn')
      expect(saved.task.attributes.gatewayDirection).toBe('Diverging')
      await expectSelected(saved.pane, '网关方向声明', '分支（Diverging）')

      await clearSelect(saved.pane, '网关方向声明')
      saved = await roundTrip(page, 'bpmn')
      expect(saved.task.attributes).not.toHaveProperty('gatewayDirection')

      pane = saved.pane
      await selectOption(pane, '网关方向声明', '未指定（Unspecified）')
      saved = await roundTrip(page, 'bpmn')
      expect(saved.task.attributes.gatewayDirection).toBe('Unspecified')

      await saved.pane.getByRole('combobox', { name: '网关方向声明', exact: true }).click()
      const mixed = page
        .locator('.ant-select-dropdown:visible .ant-select-item-option')
        .filter({ hasText: '混合（Mixed）' })
      await expect(mixed).toHaveCount(1)
      if (kind === 'exclusive')
        await expect(mixed).not.toHaveClass(/ant-select-item-option-disabled/)
      else await expect(mixed).toHaveClass(/ant-select-item-option-disabled/)
      await page.keyboard.press('Escape')
      await assertNoPageErrors(errors)
    })
  }

  for (const kind of ['break', 'continue', 'note'] as const) {
    test(`TBBPM ${kind}: text property, escaping and clear persist`, async ({ page }) => {
      const xml = fixture('tbbpm', `<${kind} id="task" name="Property task"/>`).replace(
        kind === 'note' ? 'to="task"' : '__no_replacement__',
        'to="end"'
      )
      let pane = await openFixture(page, 'tbbpm', xml)
      const label = kind === 'note' ? '注释内容' : '执行条件（可选）'
      const value = kind === 'note' ? 'Notes & <details> "quoted"' : 'remaining > 0'
      await pane.getByRole('textbox', { name: label, exact: true }).fill(value)
      let saved = await roundTrip(page, 'tbbpm')
      pane = saved.pane
      expect(saved.task.attributes[kind === 'note' ? 'comment' : 'condition']).toBe(value)
      await expect(pane.getByRole('textbox', { name: label, exact: true })).toHaveValue(value)
      await pane.getByRole('textbox', { name: label, exact: true }).fill('')
      saved = await roundTrip(page, 'tbbpm')
      expect(saved.task.attributes[kind === 'note' ? 'comment' : 'condition']).toBe('')
    })
  }
})
