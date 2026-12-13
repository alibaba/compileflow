import { expect, test, type Page } from '@playwright/test'

import { assertNoPageErrors, exportDesignerXml, shot, trackErrors } from './journey-helpers'

type Model = 'tbbpm' | 'bpmn'

function fixture(model: Model) {
  if (model === 'tbbpm') {
    return `<bpm code="condition.keyboard" name="Keyboard condition">
      <var name="amount" dataType="java.lang.Integer" inOutType="param"/>
      <start id="start" g="80,160,40,40"><transition to="decision"/></start>
      <exclusive id="decision" name="Decision" g="250,150,60,60">
        <transition to="accepted" name="Keyboard route"/>
        <transition to="other"/>
      </exclusive>
      <end id="accepted" g="440,90,40,40"/><end id="other" g="440,270,40,40"/>
    </bpm>`
  }
  return `<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
    xmlns:cf="http://www.compileflow.org" xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI"
    xmlns:dc="http://www.omg.org/spec/DD/20100524/DC" targetNamespace="urn:compileflow:condition-keyboard">
    <bpmn:process id="condition.keyboard" name="Keyboard condition" isExecutable="true">
      <bpmn:extensionElements>
        <cf:var name="amount" dataType="java.lang.Integer" inOutType="param"/>
      </bpmn:extensionElements>
      <bpmn:startEvent id="start"/><bpmn:exclusiveGateway id="decision" name="Decision"/>
      <bpmn:endEvent id="accepted"/><bpmn:endEvent id="other"/>
      <bpmn:sequenceFlow id="enter" sourceRef="start" targetRef="decision"/>
      <bpmn:sequenceFlow id="route" name="Keyboard route" sourceRef="decision" targetRef="accepted"/>
      <bpmn:sequenceFlow id="fallback" sourceRef="decision" targetRef="other"/>
    </bpmn:process>
    <bpmndi:BPMNDiagram id="diagram"><bpmndi:BPMNPlane id="plane" bpmnElement="condition.keyboard">
      <bpmndi:BPMNShape id="start_di" bpmnElement="start"><dc:Bounds x="80" y="160" width="36" height="36"/></bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="decision_di" bpmnElement="decision"><dc:Bounds x="250" y="150" width="50" height="50"/></bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="accepted_di" bpmnElement="accepted"><dc:Bounds x="440" y="90" width="36" height="36"/></bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="other_di" bpmnElement="other"><dc:Bounds x="440" y="270" width="36" height="36"/></bpmndi:BPMNShape>
    </bpmndi:BPMNPlane></bpmndi:BPMNDiagram>
  </bpmn:definitions>`
}

async function openEditor(page: Page, model: Model) {
  const edgeId = model === 'tbbpm' ? 'transition_1' : 'route'
  const edge = page.locator(`.x6-edge[data-cell-id="${edgeId}"] path`).first()
  await expect(edge).toHaveCount(1)
  await page.getByRole('button', { name: '适应画布', exact: true }).click()
  const hitPoint = () =>
    edge.evaluate((element) => {
      const path = element as SVGPathElement
      const matrix = path.getScreenCTM()
      if (!matrix) return null
      for (let fraction = 0.2; fraction < 0.9; fraction += 0.1) {
        const point = path
          .getPointAtLength(path.getTotalLength() * fraction)
          .matrixTransform(matrix)
        if (
          document.elementFromPoint(point.x, point.y)?.closest('.x6-edge') ===
          path.closest('.x6-edge')
        )
          return { x: point.x, y: point.y }
      }
      return null
    })
  await expect.poll(hitPoint).not.toBeNull()
  const point = (await hitPoint())!
  await page.mouse.dblclick(point.x, point.y)
  const trigger = page.getByRole('button', { name: /高级编辑$/ })
  await trigger.focus()
  await trigger.press('Enter')
  const dialog = page.getByRole('dialog').filter({ has: page.locator('.expression-textarea') })
  await expect(dialog).toBeVisible()
  await expect(dialog).not.toHaveClass(/ant-zoom-(?:appear|enter)/)
  return dialog
}

async function conditionFromXml(page: Page, xml: string, model: Model) {
  return page.evaluate(
    ({ value, type }) => {
      const document = new DOMParser().parseFromString(value, 'application/xml')
      if (document.querySelector('parsererror')) throw new Error('Export is not valid XML')
      const elements = [...document.getElementsByTagName('*')]
      if (type === 'tbbpm') {
        const decision = elements.find((element) => element.getAttribute('id') === 'decision')
        const route = [...(decision?.children ?? [])].find(
          (element) =>
            element.localName === 'transition' && element.getAttribute('to') === 'accepted'
        )
        if (!route) throw new Error('Conditional transition is missing')
        return route.getAttribute('condition')
      }
      const route = elements.find((element) => element.getAttribute('id') === 'route')
      const condition = [...(route?.children ?? [])].find(
        (element) => element.localName === 'conditionExpression'
      )
      if (!condition) throw new Error('Conditional sequence flow is missing')
      if (condition.getAttribute('language') !== 'java') throw new Error('Java language is missing')
      return condition.textContent
    },
    { value: xml, type: model }
  )
}

for (const model of ['tbbpm', 'bpmn'] as const) {
  test(`${model} condition buttons support Tab, Enter and Space with saved XML fidelity`, async ({
    page,
    browserName,
  }) => {
    test.setTimeout(60_000)
    const errors = trackErrors(page)
    // macOS WebKit uses Option-Tab for the native full keyboard-navigation path.
    const tabKey = browserName === 'webkit' && process.platform === 'darwin' ? 'Alt+Tab' : 'Tab'
    await page.goto(`/build/designer?source=new&modelType=${model}`)
    await expect(page).toHaveURL(/processId=/)
    await expect(page.locator('.x6-graph')).toBeVisible()
    const [chooser] = await Promise.all([
      page.waitForEvent('filechooser'),
      (async () => {
        await page.locator('.header-more-btn').click()
        await page.getByText('导入 XML', { exact: true }).click()
      })(),
    ])
    await chooser.setFiles({
      name: `keyboard.${model === 'tbbpm' ? 'bpm' : 'bpmn'}`,
      mimeType: 'application/xml',
      buffer: Buffer.from(fixture(model)),
    })
    await expect(
      page.locator('.ant-message-notice').filter({ hasText: 'XML 已导入' })
    ).toBeVisible()

    let previous = ''
    for (const [activation, operator, operatorTabs] of [
      ['Enter', '==', 2],
      ['Space', '!=', 3],
    ] as const) {
      const dialog = await openEditor(page, model)
      const input = dialog.getByRole('textbox', { name: '条件表达式', exact: true })
      await expect(input).toHaveValue(previous)
      await input.fill('')
      await input.press(tabKey)
      await expect(dialog.getByRole('button', { name: 'amount', exact: true })).toBeFocused()
      await page.keyboard.press(activation)
      await expect(input).toHaveValue('amount')
      await expect(input).toBeFocused()
      for (let tab = 0; tab < operatorTabs; tab++) await page.keyboard.press(tabKey)
      await expect(dialog.getByRole('button', { name: operator, exact: true })).toBeFocused()
      await page.keyboard.press(activation)
      await expect(input).toHaveValue(`amount ${operator} `)
      await expect(input).toBeFocused()
      await page.keyboard.press(tabKey)
      await expect(dialog.getByRole('button', { name: 'amount', exact: true })).toBeFocused()
      await page.keyboard.press(activation)
      previous = `amount ${operator} amount`
      await expect(input).toHaveValue(previous)
      await shot(page, `${model}-condition-${activation.toLowerCase()}`)
      await dialog.getByRole('button', { name: /^确\s*认$/ }).click()
      await expect(dialog).toBeHidden()
      await expect(page.getByRole('button', { name: /高级编辑$/ })).toBeFocused()
      const before = await exportDesignerXml(page)
      expect(await conditionFromXml(page, before, model)).toBe(previous)
      await page.getByRole('button', { name: /^保存(?:\s*\*)?$/ }).click()
      await expect(page.getByRole('button', { name: '已保存', exact: true })).toBeVisible()
      await page.reload()
      await expect(page.locator('.x6-graph')).toBeVisible()
      expect(await exportDesignerXml(page)).toBe(before)
    }
    const restored = await openEditor(page, model)
    await expect(restored.getByRole('textbox', { name: '条件表达式', exact: true })).toHaveValue(
      previous
    )
    await restored.getByRole('textbox', { name: '条件表达式', exact: true }).fill('discarded')
    await page.keyboard.press('Escape')
    await expect(restored).toBeHidden()
    const trigger = page.getByRole('button', { name: /高级编辑$/ })
    await expect(trigger).toBeFocused()
    await trigger.press('Enter')
    await expect(restored.getByRole('textbox', { name: '条件表达式', exact: true })).toHaveValue(
      previous
    )
    await restored.getByRole('button', { name: /^取\s*消$/ }).click()
    await expect(restored).toBeHidden()
    await expect(trigger).toBeFocused()

    const name = page.getByRole('textbox', { name: '连线名称', exact: true })
    await name.fill('Keyboard saved condition')
    await name.press('ControlOrMeta+s')
    await expect(page.getByRole('button', { name: '已保存', exact: true })).toBeVisible()
    await expect(name).toBeFocused()
    await page.reload()
    await expect(page.locator('.x6-graph')).toBeVisible()
    const saved = await exportDesignerXml(page)
    expect(saved).toContain('name="Keyboard saved condition"')
    expect(await conditionFromXml(page, saved, model)).toBe(previous)
    await assertNoPageErrors(errors)
  })
}
