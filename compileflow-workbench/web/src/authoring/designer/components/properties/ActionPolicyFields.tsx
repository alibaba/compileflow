import { useAppSelector } from '@/app/hooks'

import { selectCurrentProcess } from '../../store/editorSlice'
import type { ActionDefinition } from '../../types/action'
import type { ProcessNode } from '../../types/flowDefinition'
import { visibleActionVariableTypes } from '../../types/visibleActionVariables'

import { EffectPolicyFields } from './EffectPolicyFields'
import { InvocationPolicyFields } from './InvocationPolicyFields'

export function ActionPolicyFields({
  node,
  action,
  onChange,
}: {
  node: ProcessNode
  action: ActionDefinition
  onChange: (action: ActionDefinition) => void
}) {
  const process = useAppSelector(selectCurrentProcess)
  const variables = visibleActionVariableTypes(
    node,
    new Map((process?.nodes ?? []).map((candidate) => [candidate.id, candidate])),
    new Map((process?.variables ?? []).map((variable) => [variable.name, variable]))
  )

  return (
    <>
      <InvocationPolicyFields
        key={node.id}
        execution={action.execution}
        value={action.invocationPolicy}
        onChange={(invocationPolicy) => onChange({ ...action, invocationPolicy })}
      />
      <EffectPolicyFields
        execution={action.execution}
        value={action.effectPolicy}
        visibleVariables={variables}
        onChange={(effectPolicy) => onChange({ ...action, effectPolicy })}
      />
    </>
  )
}
