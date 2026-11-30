import { expect, test, type JSHandle, type Page } from '@playwright/test'

import { assertNoPageErrors, exportDesignerXml, shot, trackErrors } from './journey-helpers'

type Model = 'bpmn' | 'tbbpm'
type Cell = { id: string; getData: () => Record<string, unknown> }
type GraphWindow = Window & { __x6Graph?: { getCellById: (id: string) => Cell | undefined } }

function fixture(model: Model, cleared = false): string {
  if (model === 'tbbpm') {
    const nodes = `<start id="start" name="Start" g="80,100,40,40">
      <transition to="end"${cleared ? '' : ' condition="true"'}/></start>
      <note id="task" name="Review target" g="150,180,180,100"${cleared ? '' : ' comment="Old note detail"'}/>
      <end id="end" name="End" g="420,100,40,40"/>`
    return `<bpm code="cell.replacement" name="Cell replacement">${cleared ? nodes : `<subBpm id="scope" name="Scope" g="40,40,500,320">${nodes}</subBpm>`}</bpm>`
  }
  const nodes = `<bpmn:startEvent id="start"/>
    <bpmn:callActivity id="task" name="Review target"${cleared ? '' : ' calledElement="child.flow"'}/>
    <bpmn:receiveTask id="receiver" name="Receive target"${cleared ? '' : ' messageRef="message-old"'}/>
    <bpmn:serviceTask id="service" name="Service target">${cleared ? '' : '<bpmn:extensionElements><cf:action type="class" class="example.Action"/></bpmn:extensionElements>'}</bpmn:serviceTask>
    <bpmn:endEvent id="end"/>
    <bpmn:sequenceFlow id="enter" sourceRef="start" targetRef="task"/>
    <bpmn:sequenceFlow id="condition-edge" sourceRef="task" targetRef="receiver">${cleared ? '' : '<bpmn:conditionExpression xsi:type="bpmn:tFormalExpression" language="java">true</bpmn:conditionExpression>'}</bpmn:sequenceFlow>
    <bpmn:sequenceFlow id="next" sourceRef="receiver" targetRef="service"/>
    <bpmn:sequenceFlow id="leave" sourceRef="service" targetRef="end"/>`
  return `<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
    xmlns:cf="http://www.compileflow.org" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
    targetNamespace="urn:compileflow:cell-replacement">
    <bpmn:message id="message-old" name="Old message"/>
    <bpmn:process id="cell.replacement" name="Cell replacement" isExecutable="true">
      ${cleared ? nodes : `<bpmn:subProcess id="scope" name="Scope">${nodes}</bpmn:subProcess>`}
    </bpmn:process>
  </bpmn:definitions>`
}

async function applyXml(page: Page, xml: string) {
  await page.getByTestId('designer-tab-xml').click()
  await page.locator('.monaco-editor .view-lines').click()
  const selectAll = await page.evaluate(() =>
    /Macintosh/.test(navigator.userAgent) ? 'Meta+a' : 'Control+a'
  )
  await page.keyboard.press(selectAll)
  await page.keyboard.press('Backspace')
  await expect(page.locator('.monaco-editor .view-lines')).toHaveText('')
  // Firefox's synthetic multiline insertText can duplicate Monaco's textarea context.
  // This fixture has no significant text whitespace; type one line and verify the exact draft.
  const inputXml = xml.replace(/\s*\n\s*/g, ' ')
  await page.keyboard.insertText(inputXml)
  expect(await exportDesignerXml(page)).toBe(inputXml)
  await page.getByRole('button', { name: '应用到画布', exact: true }).click()
  await expect(page.getByRole('button', { name: '应用到画布', exact: true })).toBeDisabled()
  await page.getByTestId('designer-tab-visual').click()
}

async function selectProperties(page: Page, model: Model) {
  await page.getByRole('button', { name: '搜索节点（Ctrl+F）' }).click()
  const search = page.getByRole('dialog').filter({ hasText: '搜索节点' })
  await search.getByRole('searchbox', { name: '搜索节点' }).fill('task')
  await search.locator('.node-search-result-item').filter({ hasText: 'Review target' }).click()
  const properties = page.locator(`.${model}-designer-right-sider`)
  await properties.locator('.ant-tabs-tab').nth(1).click()
  return properties.getByRole('textbox', {
    name: model === 'bpmn' ? '被调用元素（calledElement）' : '注释内容',
    exact: true,
  })
}

async function captureCells(page: Page, ids: string[]) {
  return page.evaluateHandle((cellIds) => {
    const graph = (window as GraphWindow).__x6Graph
    if (!graph) throw new Error('Debug graph is unavailable')
    return cellIds.map((id) => {
      const cell = graph.getCellById(id)
      if (!cell) throw new Error(`Missing canvas cell: ${id}`)
      return cell
    })
  }, ids)
}

async function expectSameCells(page: Page, cells: JSHandle<Cell[]>) {
  expect(
    await page.evaluate(
      (saved) =>
        saved.every((cell) => (window as GraphWindow).__x6Graph?.getCellById(cell.id) === cell),
      cells
    )
  ).toBe(true)
}

async function readState(page: Page, model: Model) {
  return page.evaluate((modelType) => {
    const graph = (window as GraphWindow).__x6Graph
    if (!graph) throw new Error('Debug graph is unavailable')
    const data = (id: string) => {
      const cell = graph.getCellById(id)
      if (!cell) throw new Error(`Missing canvas cell: ${id}`)
      return cell.getData()
    }
    const target = data('task')
    const bpmn = modelType === 'bpmn'
    const action = bpmn
      ? (data('service').action as { actionType?: unknown } | undefined)
      : undefined
    return {
      value: target[bpmn ? 'calledElement' : 'comment'] ?? null,
      parentId: target[bpmn ? '__parentId' : '__compileflowParentId'] ?? null,
      condition: data(bpmn ? 'condition-edge' : 'transition_0').condition ?? null,
      messageRef: bpmn ? (data('receiver').messageRef ?? null) : null,
      actionType: action?.actionType ?? null,
    }
  }, model)
}

for (const model of ['bpmn', 'tbbpm'] as const) {
  test(`${model} clearing properties and same-ID XML replaces existing canvas data with undo`, async ({
    page,
  }) => {
    test.setTimeout(60_000)
    const errors = trackErrors(page)
    await page.goto(`/build/designer?source=new&modelType=${model}`)
    await expect(page).toHaveURL(/processId=/)
    await expect(page.locator('.x6-graph')).toBeVisible()
    await applyXml(page, fixture(model))

    const original = {
      value: model === 'bpmn' ? 'child.flow' : 'Old note detail',
      parentId: 'scope',
      condition: 'true',
      messageRef: model === 'bpmn' ? 'message-old' : null,
      actionType: model === 'bpmn' ? 'class' : null,
    }
    await expect.poll(() => readState(page, model)).toEqual(original)
    const ids =
      model === 'bpmn'
        ? ['task', 'receiver', 'service', 'condition-edge']
        : ['task', 'transition_0']
    const cells = await captureCells(page, ids)
    const targetHint = page.locator(
      `.x6-node[data-cell-id="task"] ${model === 'bpmn' ? '.bpmn-node-hint' : '.node-comment'}`
    )
    await expect(targetHint).toContainText(original.value)

    await test.step('clear through the property form, then undo through the toolbar', async () => {
      const field = await selectProperties(page, model)
      await expect(field).toHaveValue(original.value)
      await field.fill('')
      await expect.poll(() => readState(page, model)).toEqual({ ...original, value: '' })
      await expect(targetHint).toHaveCount(0)
      await expectSameCells(page, cells)
      await page.getByRole('button', { name: /撤销/ }).click()
      await expect.poll(() => readState(page, model)).toEqual(original)
      await expect(targetHint).toContainText(original.value)
      await expect(field).toHaveValue(original.value)
      await expectSameCells(page, cells)
    })

    await test.step('apply XML with the same IDs and removed fields, then undo the replacement', async () => {
      await applyXml(page, fixture(model, true))
      await expect
        .poll(() => readState(page, model))
        .toEqual({
          value: null,
          parentId: null,
          condition: null,
          messageRef: null,
          actionType: null,
        })
      await expect(targetHint).toHaveCount(0)
      if (model === 'bpmn') {
        await expect(page.locator('.x6-node[data-cell-id="receiver"] .bpmn-node-hint')).toHaveCount(
          0
        )
        await expect(page.locator('.x6-node[data-cell-id="service"] .bpmn-node-hint')).toHaveCount(
          0
        )
      }
      await expectSameCells(page, cells)
      await shot(page, `${model}-same-id-xml-clears-canvas-data`)
      await page.getByRole('button', { name: /撤销/ }).click()
      await expect.poll(() => readState(page, model)).toEqual(original)
      await expect(targetHint).toContainText(original.value)
      if (model === 'bpmn') {
        await expect(
          page.locator('.x6-node[data-cell-id="receiver"] .bpmn-node-hint')
        ).toContainText('message-old')
        await expect(page.locator('.x6-node[data-cell-id="service"] .bpmn-node-hint')).toHaveText(
          'class'
        )
      }
      await expectSameCells(page, cells)
      await shot(page, `${model}-undo-restores-canvas-data`)
    })
    await cells.dispose()
    await assertNoPageErrors(errors)
  })
}
