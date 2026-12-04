import { fireEvent, render, screen } from '@testing-library/react'
import { Form } from 'antd'
import { describe, expect, test, vi } from 'vitest'

import type { BpmnNode } from '../../types/flowDefinition'
import type { TbbpmNode } from '../../types/tbbpm'
import type { WaitDeadline } from '../../types/waitDeadline'
import ReceiveTaskPropertiesTab from '../properties/ReceiveTaskPropertiesTab'
import { TimerTaskPropertiesTab } from '../properties/TimerTaskPropertiesTab'
import { WaitDeadlineFields } from '../properties/WaitDeadlineFields'
import { WaitTargetField } from '../properties/WaitTargetField'
import { WaitTaskPropertiesTab } from '../properties/WaitTaskPropertiesTab'

const dispatch = vi.hoisted(() => vi.fn())

vi.mock('@/app/hooks', () => ({
  useAppDispatch: () => dispatch,
  useAppSelector: () => ({
    variables: [
      {
        name: 'waitOutcome',
        type: 'com.alibaba.compileflow.durable.api.wait.WaitOutcome',
        inOutType: 'inner',
      },
      {
        name: 'input',
        type: 'com.alibaba.compileflow.durable.api.wait.WaitOutcome',
        inOutType: 'param',
      },
      {
        name: 'initialized',
        type: 'com.alibaba.compileflow.durable.api.wait.WaitOutcome',
        inOutType: 'inner',
        defaultValue: '',
      },
      {
        name: 'output',
        type: 'com.alibaba.compileflow.durable.api.wait.WaitOutcome',
        inOutType: 'return',
      },
      { name: 'shortType', type: 'WaitOutcome', inOutType: 'inner' },
      { name: 'text', type: 'java.lang.String', inOutType: 'inner' },
    ],
    messages: [{ id: 'decision', name: 'decided' }],
  }),
}))

vi.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}))

describe('Wait outcome property panels', () => {
  test.each(['waitTask', 'bpmn:ReceiveTask'] as const)(
    '%s shows the timeout hint only for a bounded Wait with outputs and no outcome',
    (type) => {
      const onUpdate = vi.fn()
      const outputs = [{ direction: 'output' as const, source: 'reply', target: 'text' }]
      const panel = (
        wait: WaitDeadline & Pick<TbbpmNode['properties'], 'waitOutputs' | 'outcomeVariable'>
      ) => {
        const node = { id: 'wait', position: { x: 0, y: 0 }, properties: wait }
        return type === 'bpmn:ReceiveTask' ? (
          <ReceiveTaskPropertiesTab node={{ ...node, type }} onUpdate={onUpdate} />
        ) : (
          <WaitTaskPropertiesTab node={{ ...node, type }} onUpdate={onUpdate} />
        )
      }
      const hint = 'designer.props.wait.timeoutOutputsHint'
      const { rerender } = render(panel({ waitOutputs: outputs }))
      expect(screen.queryByText(hint)).not.toBeInTheDocument()
      rerender(panel({ timeout: 'PT30S' }))
      expect(screen.queryByText(hint)).not.toBeInTheDocument()
      const deadlines: WaitDeadline[] = [
        { timeout: 'PT30S' },
        { timeoutExpression: 'window' },
        { deadlineAt: '2030-04-05T16:00:00Z' },
        { deadlineAtExpression: 'closesAt' },
      ]
      for (const deadline of deadlines) {
        rerender(panel({ ...deadline, waitOutputs: outputs }))
        expect(screen.getByRole('note')).toHaveTextContent(hint)
      }
      rerender(panel({ timeout: 'PT30S', waitOutputs: outputs, outcomeVariable: 'waitOutcome' }))
      expect(screen.queryByText(hint)).not.toBeInTheDocument()
      expect(onUpdate).not.toHaveBeenCalled()
    }
  )

  test.each(
    (['waitTask', 'bpmn:ReceiveTask'] as const).flatMap((type) =>
      ['waitOutcome', 'output', 'input', 'initialized'].map((target) => ({ type, target }))
    )
  )('$type selects the eligible $target outcome variable', ({ type, target }) => {
    const onUpdate = vi.fn()
    const common = {
      id: 'wait',
      position: { x: 0, y: 0 },
      properties: { event: 'decided', messageRef: 'decision', timeoutExpression: 'waitDuration' },
    }
    if (type === 'bpmn:ReceiveTask') {
      const node: BpmnNode = { ...common, type }
      render(<ReceiveTaskPropertiesTab node={node} onUpdate={onUpdate} />)
    } else {
      const node: TbbpmNode = { ...common, type }
      render(<WaitTaskPropertiesTab node={node} onUpdate={onUpdate} />)
    }
    fireEvent.mouseDown(
      screen.getByRole('combobox', { name: 'designer.props.wait.outcomeVariable' })
    )
    expect(screen.queryByText('shortType')).not.toBeInTheDocument()
    expect(screen.queryByText('text')).not.toBeInTheDocument()
    fireEvent.click(screen.getByText(target, { selector: '.ant-select-item-option-content' }))
    expect(onUpdate.mock.lastCall?.[0]).toBe('wait')
    expect(onUpdate.mock.lastCall?.[1].outcomeVariable).toBe(target)
  })

  test('does not select an outcome variable by default', () => {
    const onChange = vi.fn()
    const { container } = render(
      <Form>
        <WaitTargetField value={undefined} onChange={onChange} />
      </Form>
    )
    expect(container.querySelector('.ant-select-selection-item')).not.toBeInTheDocument()
    expect(screen.getByText('designer.props.common.optional')).toBeInTheDocument()
    expect(onChange).not.toHaveBeenCalled()
  })

  test('preserves and identifies an invalid imported target until edited', () => {
    const onChange = vi.fn()
    render(
      <Form>
        <WaitTargetField value="removedVariable" onChange={onChange} />
      </Form>
    )
    expect(screen.getByText('removedVariable')).toBeInTheDocument()
    expect(screen.getByText('designer.props.wait.outcomeVariableInvalid')).toBeInTheDocument()
    expect(onChange).not.toHaveBeenCalled()
  })

  test('clears the optional target without replacing it with an empty identity', () => {
    const onChange = vi.fn()
    const { container } = render(
      <Form>
        <WaitTargetField value="waitOutcome" onChange={onChange} />
      </Form>
    )
    fireEvent.click(container.querySelector('.ant-select-clear')!)
    expect(onChange).toHaveBeenCalled()
    expect(onChange.mock.lastCall?.[0]).toBeUndefined()
  })
})
describe('trigger entry properties', () => {
  test('commits a typed message ID when focus leaves the autocomplete', () => {
    dispatch.mockClear()
    const onUpdate = vi.fn()
    const node: BpmnNode = {
      id: 'wait',
      type: 'bpmn:ReceiveTask',
      position: { x: 0, y: 0 },
      properties: {},
    }
    const view = render(<ReceiveTaskPropertiesTab node={node} onUpdate={onUpdate} />)
    const input = screen.getByRole('combobox', {
      name: 'designer.props.node.receiveTask.messageId',
    })
    fireEvent.focus(input)
    fireEvent.change(input, { target: { value: ' new-message ' } })
    expect(onUpdate).toHaveBeenLastCalledWith('wait', { messageRef: ' new-message ' })
    view.rerender(
      <ReceiveTaskPropertiesTab
        node={{ ...node, properties: { messageRef: ' new-message ' } }}
        onUpdate={onUpdate}
      />
    )

    fireEvent.blur(
      screen.getByRole('combobox', { name: 'designer.props.node.receiveTask.messageId' })
    )

    expect(onUpdate).toHaveBeenLastCalledWith('wait', { messageRef: 'new-message' })
    expect(dispatch).toHaveBeenLastCalledWith(
      expect.objectContaining({
        payload: {
          messages: [
            { id: 'decision', name: 'decided' },
            { id: 'new-message', name: 'new-message' },
          ],
        },
      })
    )
  })

  test.each([undefined, 'decided'])('explains and preserves the event selector %s', (event) => {
    const node: TbbpmNode = {
      id: 'wait',
      type: 'waitTask',
      position: { x: 0, y: 0 },
      properties: { event },
    }
    render(<WaitTaskPropertiesTab node={node} onUpdate={vi.fn()} />)
    expect(screen.getByText('designer.props.node.waitTask.desc')).toBeInTheDocument()
    expect(screen.getByText('designer.props.node.waitTask.triggerTip')).toBeInTheDocument()
  })

  test.each([
    ['decision', 'decided'],
    ['unresolved', ''],
  ])('displays the resolved event name for messageRef %s', (messageRef, expected) => {
    const node: BpmnNode = {
      id: 'wait',
      type: 'bpmn:ReceiveTask',
      position: { x: 0, y: 0 },
      properties: { messageRef },
    }
    render(<ReceiveTaskPropertiesTab node={node} onUpdate={vi.fn()} />)
    expect(
      screen.getByRole('textbox', { name: 'designer.props.node.receiveTask.eventName' })
    ).toHaveValue(expected)
    expect(screen.getByText('designer.props.node.waitTask.triggerTip')).toBeInTheDocument()
  })
})

describe('unified Wait event selection', () => {
  test('requires an explicit event name after opting in and removes it only when opted out', () => {
    const update = vi.fn()
    const base: TbbpmNode = {
      id: 'wait',
      type: 'waitTask',
      position: { x: 0, y: 0 },
      properties: {},
    }
    const view = render(<WaitTaskPropertiesTab node={base} onUpdate={update} />)
    const selector = 'designer.props.node.waitTask.eventEnabled'
    expect(
      screen.queryByRole('textbox', { name: 'designer.props.node.waitTask.eventName' })
    ).not.toBeInTheDocument()
    fireEvent.click(screen.getByRole('switch', { name: selector }))
    expect(update).toHaveBeenLastCalledWith('wait', { event: '' })
    view.rerender(
      <WaitTaskPropertiesTab node={{ ...base, properties: { event: 'ready' } }} onUpdate={update} />
    )
    fireEvent.change(
      screen.getByRole('textbox', { name: 'designer.props.node.waitTask.eventName' }),
      { target: { value: '' } }
    )
    expect(update).toHaveBeenLastCalledWith('wait', { event: '' })
    fireEvent.click(screen.getByRole('switch', { name: selector }))
    expect(update).toHaveBeenLastCalledWith('wait', { event: undefined })
  })
})

describe('time schedule property panels', () => {
  test('shows conflicting deadlines without rewriting them and retains the explicitly selected value', () => {
    const onChange = vi.fn()
    render(
      <Form>
        <WaitDeadlineFields
          value={{ timeout: 'PT5S', deadlineAt: '2030-04-05T16:00:00Z' }}
          onChange={onChange}
        />
      </Form>
    )
    expect(screen.getAllByText('designer.props.common.chooseOneSource').length).toBeGreaterThan(0)
    expect(onChange).not.toHaveBeenCalled()
    fireEvent.mouseDown(screen.getByRole('combobox', { name: 'designer.props.wait.deadline' }))
    fireEvent.click(
      screen.getByText('designer.props.wait.timeout', {
        selector: '.ant-select-item-option-content',
      })
    )
    expect(onChange).toHaveBeenLastCalledWith({
      timeout: 'PT5S',
      timeoutExpression: undefined,
      deadlineAt: undefined,
      deadlineAtExpression: undefined,
    })
  })

  test('shows conflicting Timer schedules and keeps the selected fixed value', () => {
    const onUpdate = vi.fn()
    const node: TbbpmNode = {
      id: 'timer',
      type: 'timerTask',
      position: { x: 0, y: 0 },
      properties: { duration: 'PT2S', durationExpression: 'delay' },
    }
    render(<TimerTaskPropertiesTab node={node} onUpdate={onUpdate} />)
    expect(screen.getAllByText('designer.props.common.chooseOneSource').length).toBeGreaterThan(0)
    expect(onUpdate).not.toHaveBeenCalled()
    fireEvent.mouseDown(
      screen.getByRole('combobox', { name: 'designer.props.node.timerTask.scheduleType' })
    )
    fireEvent.click(
      screen.getByText('designer.props.node.timerTask.duration', {
        selector: '.ant-select-item-option-content',
      })
    )
    expect(onUpdate).toHaveBeenLastCalledWith('timer', {
      duration: 'PT2S',
      durationExpression: undefined,
      wakeAt: undefined,
      wakeAtExpression: undefined,
    })
  })

  test('switches from a fixed Wait deadline to a relative timeout expression', () => {
    const onChange = vi.fn()
    render(
      <Form>
        <WaitDeadlineFields value={{ deadlineAt: '2026-12-01T09:00:00Z' }} onChange={onChange} />
      </Form>
    )
    fireEvent.mouseDown(screen.getByRole('combobox', { name: 'designer.props.wait.deadline' }))
    fireEvent.click(
      screen.getByText('designer.props.wait.timeoutExpression', {
        selector: '.ant-select-item-option-content',
      })
    )
    expect(onChange).toHaveBeenLastCalledWith({
      timeout: undefined,
      timeoutExpression: '',
      deadlineAt: undefined,
      deadlineAtExpression: undefined,
    })
  })

  test('selects a literal wakeAt and clears the previous Timer schedule', () => {
    const onUpdate = vi.fn()
    const node: TbbpmNode = {
      id: 'timer',
      type: 'timerTask',
      position: { x: 0, y: 0 },
      properties: { duration: 'PT1S' },
    }
    render(<TimerTaskPropertiesTab node={node} onUpdate={onUpdate} />)
    fireEvent.mouseDown(
      screen.getByRole('combobox', { name: 'designer.props.node.timerTask.scheduleType' })
    )
    fireEvent.click(
      screen.getByText('designer.props.node.timerTask.wakeAt', {
        selector: '.ant-select-item-option-content',
      })
    )
    expect(onUpdate).toHaveBeenLastCalledWith('timer', {
      duration: undefined,
      durationExpression: undefined,
      wakeAt: '',
      wakeAtExpression: undefined,
    })
  })
})
