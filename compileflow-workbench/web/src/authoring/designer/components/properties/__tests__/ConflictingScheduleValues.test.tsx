import { fireEvent, render, screen, within } from '@testing-library/react'
import { Form } from 'antd'
import { describe, expect, test, vi } from 'vitest'

import type { TbbpmNode } from '@/shared/processes/types/tbbpm'

import { ConflictingScheduleValues } from '../ConflictingScheduleValues'
import { TimerTaskPropertiesTab } from '../TimerTaskPropertiesTab'
import { WaitDeadlineFields } from '../WaitDeadlineFields'

vi.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}))

const conflictLabel = 'designer.props.common.scheduleConflictValues'
const conflictRegion = () => screen.getByRole('region', { name: conflictLabel })

describe('conflicting schedule values', () => {
  test('shows all original wait values without changing them, then retains only the selected value', () => {
    const onChange = vi.fn()
    const timeoutExpression = 'java.time.Duration.ofSeconds(customerRequest.getTimeoutSeconds())'
    const view = render(
      <Form>
        <WaitDeadlineFields
          value={{ timeout: 'PT5S', timeoutExpression, deadlineAt: '2030-04-05T16:00:00Z' }}
          onChange={onChange}
        />
      </Form>
    )
    const region = within(conflictRegion())
    expect(region.getByText('designer.props.wait.timeout')).toBeVisible()
    expect(region.getByText('PT5S')).toBeVisible()
    expect(region.getByText(timeoutExpression)).toBeVisible()
    expect(region.getByText('2030-04-05T16:00:00Z')).toBeVisible()
    expect(region.getByText('designer.props.common.scheduleConflictHelp')).toBeVisible()
    expect(onChange).not.toHaveBeenCalled()

    fireEvent.mouseDown(screen.getByRole('combobox', { name: 'designer.props.wait.deadline' }))
    fireEvent.click(
      screen.getByText('designer.props.wait.timeoutExpression', {
        selector: '.ant-select-item-option-content',
      })
    )
    const resolved = {
      timeout: undefined,
      timeoutExpression,
      deadlineAt: undefined,
      deadlineAtExpression: undefined,
    }
    expect(onChange).toHaveBeenCalledWith(resolved)
    view.rerender(
      <Form>
        <WaitDeadlineFields value={resolved} onChange={onChange} />
      </Form>
    )
    expect(screen.queryByRole('region', { name: conflictLabel })).not.toBeInTheDocument()
    expect(
      screen.getByRole('textbox', { name: 'designer.props.wait.timeoutExpression' })
    ).toHaveValue(timeoutExpression)
  })

  test('shows timer conflict values and removes the preview after resolution', () => {
    const onUpdate = vi.fn()
    const node: TbbpmNode = {
      id: 'timer',
      type: 'timerTask',
      position: { x: 0, y: 0 },
      properties: { duration: 'PT2S', durationExpression: 'delay' },
    }
    const view = render(<TimerTaskPropertiesTab node={node} onUpdate={onUpdate} />)
    expect(within(conflictRegion()).getByText('PT2S')).toBeVisible()
    expect(within(conflictRegion()).getByText('delay')).toBeVisible()
    expect(onUpdate).not.toHaveBeenCalled()

    fireEvent.mouseDown(
      screen.getByRole('combobox', { name: 'designer.props.node.timerTask.scheduleType' })
    )
    fireEvent.click(
      screen.getByText('designer.props.node.timerTask.duration', {
        selector: '.ant-select-item-option-content',
      })
    )
    expect(onUpdate).toHaveBeenCalledWith('timer', {
      duration: 'PT2S',
      durationExpression: undefined,
      wakeAt: undefined,
      wakeAtExpression: undefined,
    })
    view.rerender(
      <TimerTaskPropertiesTab
        node={{ ...node, properties: { duration: 'PT2S' } }}
        onUpdate={onUpdate}
      />
    )
    expect(screen.queryByRole('region', { name: conflictLabel })).not.toBeInTheDocument()
    expect(
      screen.getByRole('textbox', { name: 'designer.props.node.timerTask.duration' })
    ).toHaveValue('PT2S')
  })

  test('distinguishes empty strings, whitespace and unsupported shapes', () => {
    render(
      <ConflictingScheduleValues
        entries={[
          { label: 'Empty', value: '' },
          { label: 'Whitespace', value: '  ' },
          { label: 'Unsupported', value: { duration: 42 } },
          { label: 'Literal', value: '<example>' },
        ]}
      />
    )
    const region = within(conflictRegion())
    expect(region.getByText('""', { selector: 'code' })).toBeVisible()
    expect(
      region.getByText('"  "', { selector: 'code', normalizer: (value) => value })
    ).toBeVisible()
    expect(region.getByText('designer.props.common.propertyValueInvalidShape')).toBeVisible()
    expect(region.getByText('<example>', { selector: 'code' })).toBeVisible()
  })
})
