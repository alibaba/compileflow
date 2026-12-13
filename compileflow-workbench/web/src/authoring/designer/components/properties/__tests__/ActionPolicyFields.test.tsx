import { fireEvent, screen } from '@testing-library/react'
import { expect, test, vi } from 'vitest'

import type { ActionDefinition, EffectPolicy } from '@/shared/processes/types/action'
import { EFFECT_RECOVERY_PLAN_TYPE } from '@/shared/processes/types/effectPolicy'
import { renderWithAntd } from '@/test/renderWithAntd'

import { parseClipboardData } from '../../../hooks/clipboardData'
import { ActionEditor } from '../ActionEditor'
import { EffectPolicyFields } from '../EffectPolicyFields'
import { InvocationPolicyFields } from '../InvocationPolicyFields'

vi.mock('@/app/hooks', () => ({ useAppSelector: () => ({ variables: [] }) }))
vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))
vi.mock('../ScriptSourceEditor', () => ({ ScriptSourceEditor: () => null }))

const variables = new Map<string, string>([
  ['validPlan', EFFECT_RECOVERY_PLAN_TYPE],
  ['wrongType', 'String'],
])
const adapter = { actionType: 'class' as const, className: 'example.Query' }
const base = { execution: 'effect' as const, visibleVariables: variables }
const invocationSwitch = 'designer.props.common.invocationPolicyEnabled'
const effectSwitch = 'designer.props.common.effectPolicyEnabled'
const mode = 'designer.props.common.effectPolicyMode'
const plan = 'designer.props.common.recoveryPlanVariable'

async function choose(label: string, option: string) {
  fireEvent.mouseDown(screen.getByRole('combobox', { name: label }))
  fireEvent.click(await screen.findByText(option, { selector: '.ant-select-item-option-content' }))
}

test('cannot create an ordinary invocation policy for an Effect, but can explicitly remove an imported one', () => {
  const onChange = vi.fn()
  const view = renderWithAntd(<InvocationPolicyFields execution="effect" onChange={onChange} />)
  expect(screen.queryByRole('switch', { name: invocationSwitch })).not.toBeInTheDocument()
  view.rerender(
    <InvocationPolicyFields execution="effect" value={{ timeout: 'PT3S' }} onChange={onChange} />
  )
  expect(screen.getByText('designer.props.common.invocationPolicyInapplicable')).toBeInTheDocument()
  expect(onChange).not.toHaveBeenCalled()
  fireEvent.click(screen.getByRole('switch', { name: invocationSwitch }))
  expect(onChange).toHaveBeenLastCalledWith(undefined)
})

test.each([undefined, 'replayable'] as const)(
  'allows deleting an imported incompatible Effect policy for %s',
  (execution) => {
    const onChange = vi.fn()
    const view = renderWithAntd(
      <EffectPolicyFields execution={execution} visibleVariables={variables} onChange={onChange} />
    )
    expect(screen.queryByRole('switch', { name: effectSwitch })).not.toBeInTheDocument()
    view.rerender(
      <EffectPolicyFields
        execution={execution}
        visibleVariables={variables}
        value={{ recovery: 'manual' }}
        onChange={onChange}
      />
    )
    expect(screen.getByText('designer.props.common.effectPolicyInapplicable')).toBeInTheDocument()
    expect(screen.getByRole('switch', { name: effectSwitch })).toBeEnabled()
    expect(onChange).not.toHaveBeenCalled()
    fireEvent.click(screen.getByRole('switch', { name: effectSwitch }))
    expect(onChange).toHaveBeenLastCalledWith(undefined)
  }
)

test.each(['static', 'dynamic'] as const)(
  'explicitly resolves mixed policy to %s while retaining that source',
  async (choice) => {
    const onChange = vi.fn()
    const value: EffectPolicy = {
      recoveryPlanVariable: 'validPlan',
      recovery: 'reconcile',
      maxAttempts: 3,
      maxReconcileAttempts: 4,
      recoveryDelay: 'PT2S',
      maxRecoveryDuration: 'PT1H',
      reconcileAction: adapter,
    }
    renderWithAntd(<EffectPolicyFields {...base} value={value} onChange={onChange} />)
    expect(screen.getAllByText('designer.props.common.chooseOneSource').length).toBeGreaterThan(0)
    expect(onChange).not.toHaveBeenCalled()
    await choose(
      mode,
      choice === 'static'
        ? 'designer.props.common.effectPolicyStatic'
        : 'designer.props.common.effectPolicyDynamic'
    )
    expect(onChange).toHaveBeenLastCalledWith(
      choice === 'static'
        ? { ...value, recoveryPlanVariable: undefined }
        : { recoveryPlanVariable: 'validPlan', reconcileAction: adapter }
    )
  }
)

test('lists only valid typed variables and preserves an invalid imported value until repaired', async () => {
  const onChange = vi.fn()
  renderWithAntd(
    <EffectPolicyFields
      {...base}
      value={{ recoveryPlanVariable: 'wrongType' }}
      onChange={onChange}
    />
  )
  expect(screen.getByText('designer.props.common.recoveryPlanVariableInvalid')).toBeInTheDocument()
  expect(screen.getByText('wrongType')).toBeInTheDocument()
  expect(onChange).not.toHaveBeenCalled()
  await choose(plan, 'validPlan')
  expect(onChange).toHaveBeenLastCalledWith({ recoveryPlanVariable: 'validPlan' })
})

test.each([
  { label: 'single-character array', rawName: ['p'] },
  { label: 'array-like object', rawName: { 0: 'p', length: 1 } },
  { label: 'plain object', rawName: { plan: 'invalid' } },
  { label: 'null', rawName: null },
  { label: 'number', rawName: 42 },
])(
  'keeps a clipboard $label recovery plan unchanged until explicitly repaired',
  async ({ rawName }) => {
    const clipboard = parseClipboardData(
      JSON.stringify({
        modelType: 'TBBPM',
        nodes: [
          {
            id: 'effect',
            type: 'autoTask',
            position: { x: 0, y: 0 },
            properties: {
              action: {
                actionType: 'class',
                className: 'example.Send',
                execution: 'effect',
                effectPolicy: { recoveryPlanVariable: rawName },
              },
            },
          },
        ],
        connections: [],
        messages: [],
        timestamp: Date.now(),
      })
    )
    expect(clipboard).not.toBeNull()
    const action = clipboard!.nodes[0]!.properties.action as ActionDefinition
    const value = action.effectPolicy!
    expect(value.recoveryPlanVariable).toEqual(rawName)

    const onChange = vi.fn()
    renderWithAntd(<EffectPolicyFields {...base} value={value} onChange={onChange} />)
    expect(
      screen.getByText('designer.props.common.recoveryPlanVariableInvalid')
    ).toBeInTheDocument()
    const selector = screen.getByRole('combobox', { name: plan })
    expect(selector).toHaveValue('')
    expect(onChange).not.toHaveBeenCalled()

    fireEvent.mouseDown(selector)
    const option = await screen.findByText('validPlan', {
      selector: '.ant-select-item-option-content',
    })
    expect(onChange).not.toHaveBeenCalled()
    expect(value.recoveryPlanVariable).toEqual(rawName)
    fireEvent.click(option)
    expect(onChange).toHaveBeenCalledTimes(1)
    expect(onChange).toHaveBeenLastCalledWith({ recoveryPlanVariable: 'validPlan' })
    expect(value.recoveryPlanVariable).toEqual(rawName)
  }
)

test('switching from a dynamic policy with an adapter does not silently authorize reconciliation', async () => {
  const onChange = vi.fn()
  renderWithAntd(
    <EffectPolicyFields
      {...base}
      value={{ recoveryPlanVariable: 'validPlan', reconcileAction: adapter }}
      onChange={onChange}
    />
  )
  await choose(mode, 'designer.props.common.effectPolicyStatic')
  expect(onChange).toHaveBeenLastCalledWith({ recovery: 'manual', reconcileAction: adapter })
})

test.each([
  { recovery: 'manual', maxAttempts: 1, maxReconcileAttempts: 2, reconcileAction: adapter },
  {
    recovery: 'retry',
    maxAttempts: 3,
    recoveryDelay: 'PT3S',
    maxReconcileAttempts: 2,
    reconcileAction: adapter,
  },
] as const)(
  'repairs hidden inapplicable static fields while preserving allowed fields (%s)',
  (value) => {
    const onChange = vi.fn()
    renderWithAntd(<EffectPolicyFields {...base} value={value} onChange={onChange} />)
    expect(screen.getByText('designer.props.common.effectRecoveryConflict')).toBeInTheDocument()
    expect(onChange).not.toHaveBeenCalled()
    fireEvent.click(
      screen.getByRole('button', {
        name: 'designer.props.common.removeIncompatibleRecoverySettings',
      })
    )
    expect(onChange).toHaveBeenLastCalledWith(
      expect.objectContaining({
        recovery: value.recovery,
        maxAttempts: value.maxAttempts,
        maxReconcileAttempts: undefined,
        reconcileAction: undefined,
      })
    )
    if (value.recovery === 'retry') expect(onChange.mock.lastCall?.[0].recoveryDelay).toBe('PT3S')
  }
)

test('changing execution preserves the declared policy for explicit user repair', async () => {
  const onChange = vi.fn()
  const action: ActionDefinition = {
    actionType: 'class',
    className: 'example.Send',
    execution: 'effect',
    effectPolicy: { recovery: 'retry', maxAttempts: 2, recoveryDelay: 'PT1S' },
  }
  renderWithAntd(<ActionEditor value={action} onChange={onChange} />)
  await choose('designer.props.common.execution', 'designer.props.common.executionReplayable')
  expect(onChange).toHaveBeenLastCalledWith({ ...action, execution: 'replayable' })
})

test('configured advanced settings remain discoverable when a basic panel receives a tuned policy', () => {
  const onChange = vi.fn()
  const view = renderWithAntd(
    <InvocationPolicyFields value={{ maxAttempts: 1 }} onChange={onChange} />
  )
  expect(screen.getByText('designer.props.common.invocationAdvanced')).toBeInTheDocument()
  view.rerender(
    <InvocationPolicyFields
      value={{ maxAttempts: 3, attemptTimeout: 'PT5S' }}
      onChange={onChange}
    />
  )
  const title = screen.getByText('designer.props.common.invocationAdvancedConfigured')
  expect(title).toBeInTheDocument()
  fireEvent.click(title)
  expect(screen.getByRole('textbox', { name: 'designer.props.common.attemptTimeout' })).toHaveValue(
    'PT5S'
  )
  expect(onChange).not.toHaveBeenCalled()
})
