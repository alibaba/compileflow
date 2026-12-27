import { fireEvent, screen } from '@testing-library/react'
import { expect, test, vi } from 'vitest'

import type { ActionDefinition, EffectPolicy } from '@/shared/processes/types/action'
import type { InvocationPolicy } from '@/shared/processes/types/invocationPolicy'
import { renderWithAntd } from '@/test/renderWithAntd'

import { parseClipboardData } from '../../../hooks/clipboardData'
import { EffectPolicyFields } from '../EffectPolicyFields'
import { InvocationPolicyFields } from '../InvocationPolicyFields'

vi.mock('@/app/hooks', () => ({ useAppSelector: () => ({ nodes: [], variables: [] }) }))
vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))
vi.mock('../ScriptSourceEditor', () => ({ ScriptSourceEditor: () => null }))

type PolicyKind = 'invocationPolicy' | 'effectPolicy'
type PolicyValue = InvocationPolicy | EffectPolicy

function mountClipboardPolicy(kind: PolicyKind, rawPolicy: Record<string, unknown>) {
  const clipboard = parseClipboardData(
    JSON.stringify({
      modelType: 'TBBPM',
      nodes: [
        {
          id: 'action',
          type: 'autoTask',
          position: { x: 0, y: 0 },
          properties: {
            action: {
              actionType: 'class',
              className: 'example.Send',
              execution: kind === 'effectPolicy' ? 'effect' : 'replayable',
              [kind]: rawPolicy,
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
  const value = action[kind]!
  expect(value).toStrictEqual(rawPolicy)
  const original = JSON.stringify(clipboard)
  const onChange = vi.fn<(policy: PolicyValue | undefined) => void>()
  renderWithAntd(
    kind === 'invocationPolicy' ? (
      <InvocationPolicyFields
        execution="replayable"
        value={value as InvocationPolicy}
        onChange={onChange}
      />
    ) : (
      <EffectPolicyFields
        execution="effect"
        value={value as EffectPolicy}
        visibleVariables={new Map()}
        onChange={onChange}
      />
    )
  )
  const toggle = screen.getByRole('switch', {
    name: `designer.props.common.${kind}Enabled`,
  })
  return { clipboard, original, onChange, toggle }
}

test.each(['retry', 'reconcile'] as const)(
  'only explains the independent query budget for %s when applicable',
  (recovery) => {
    mountClipboardPolicy('effectPolicy', {
      recovery,
      maxAttempts: 2,
      recoveryDelay: 'PT1S',
      ...(recovery === 'reconcile' ? { maxReconcileAttempts: 3 } : {}),
    })
    expect(
      screen.getByRole('spinbutton', { name: 'designer.props.common.effectMaxAttempts' })
    ).toHaveValue('2')
    const hint = screen.queryByText('designer.props.common.maxReconcileAttemptsHelp')
    if (recovery === 'reconcile') expect(hint).toBeVisible()
    else expect(hint).not.toBeInTheDocument()
  }
)

const malformedFields = [
  ...[
    'timeout',
    'attemptTimeout',
    'initialBackoff',
    'maxBackoff',
    'maxAttempts',
    'backoffMultiplier',
    'retryOn',
    'onFailure',
    'jitter',
  ].map((field) => ({
    kind: 'invocationPolicy' as const,
    field,
    policy: { [field]: { toString: null } },
  })),
  ...[
    'recovery',
    'recoveryDelay',
    'maxRecoveryDuration',
    'maxAttempts',
    'maxReconcileAttempts',
  ].map((field) => ({
    kind: 'effectPolicy' as const,
    field,
    policy: {
      recovery: field === 'maxReconcileAttempts' ? 'reconcile' : 'retry',
      [field]: { toString: null },
    },
  })),
]

test.each(malformedFields)(
  'retains clipboard $kind.$field with an invalid value until explicitly disabled',
  ({ kind, policy }) => {
    const { clipboard, original, onChange, toggle } = mountClipboardPolicy(kind, policy)
    expect(screen.getByText('designer.props.common.policyInvalidShape')).toBeInTheDocument()
    expect(toggle).toBeChecked()
    expect(screen.queryByRole('textbox')).not.toBeInTheDocument()
    expect(screen.queryByRole('spinbutton')).not.toBeInTheDocument()
    expect(JSON.stringify(clipboard)).toBe(original)
    expect(onChange).not.toHaveBeenCalled()

    fireEvent.click(toggle)

    expect(onChange).toHaveBeenCalledTimes(1)
    expect(onChange).toHaveBeenLastCalledWith(undefined)
    expect(JSON.stringify(clipboard)).toBe(original)
  }
)

const editablePolicies: Array<{
  kind: PolicyKind
  label: string
  policy: Record<string, unknown>
  textLabel: string
  textValue: string
  countLabel: string
  countValue: number
}> = [
  {
    kind: 'invocationPolicy',
    label: 'valid settings',
    policy: { timeout: 'PT3S', maxAttempts: 2, retryOn: 'transient' },
    textLabel: 'designer.props.common.invocationTimeout',
    textValue: 'PT3S',
    countLabel: 'designer.props.common.maxAttempts',
    countValue: 2,
  },
  {
    kind: 'invocationPolicy',
    label: 'invalid primitive drafts',
    policy: {
      timeout: 'not-a-duration',
      maxAttempts: 0,
      attemptTimeout: '',
      initialBackoff: '',
      maxBackoff: '',
      backoffMultiplier: 0,
      retryOn: 'future-policy',
      onFailure: 'future-policy',
      jitter: 'future-mode',
    },
    textLabel: 'designer.props.common.invocationTimeout',
    textValue: 'not-a-duration',
    countLabel: 'designer.props.common.maxAttempts',
    countValue: 0,
  },
  {
    kind: 'effectPolicy',
    label: 'valid settings',
    policy: { recovery: 'retry', maxAttempts: 2, recoveryDelay: 'PT1S' },
    textLabel: 'designer.props.common.recoveryDelay',
    textValue: 'PT1S',
    countLabel: 'designer.props.common.effectMaxAttempts',
    countValue: 2,
  },
  {
    kind: 'effectPolicy',
    label: 'invalid primitive drafts',
    policy: {
      recovery: 'future-mode',
      maxAttempts: 0,
      recoveryDelay: 'not-a-duration',
      maxRecoveryDuration: '',
    },
    textLabel: 'designer.props.common.recoveryDelay',
    textValue: 'not-a-duration',
    countLabel: 'designer.props.common.effectMaxAttempts',
    countValue: 0,
  },
]

test.each(editablePolicies)(
  'keeps $kind $label editable without changing the clipboard model',
  ({ kind, policy, textLabel, textValue, countLabel, countValue }) => {
    const { clipboard, original, onChange, toggle } = mountClipboardPolicy(kind, policy)
    expect(screen.queryByText('designer.props.common.policyInvalidShape')).not.toBeInTheDocument()
    expect(screen.getByRole('textbox', { name: textLabel })).toHaveValue(textValue)
    expect(screen.getByRole('spinbutton', { name: countLabel })).toHaveValue(String(countValue))
    expect(toggle).toBeChecked()
    expect(onChange).not.toHaveBeenCalled()
    expect(JSON.stringify(clipboard)).toBe(original)

    fireEvent.click(toggle)

    expect(onChange).toHaveBeenCalledTimes(1)
    expect(onChange).toHaveBeenLastCalledWith(undefined)
    expect(JSON.stringify(clipboard)).toBe(original)
  }
)
