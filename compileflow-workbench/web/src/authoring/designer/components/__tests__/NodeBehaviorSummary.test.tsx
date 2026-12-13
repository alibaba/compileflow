import { fireEvent, render, screen } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'

import type { TbbpmNode } from '@/shared/processes/types/tbbpm'

import { declaredMappings, describeNodeBehavior, NodeBehaviorSummary } from '../NodeBehaviorSummary'

const node: TbbpmNode = {
  id: 'charge',
  type: 'autoTask',
  name: 'Charge order',
  position: { x: 0, y: 0 },
  properties: {
    action: {
      actionType: 'bean',
      bean: 'payments',
      method: 'charge',
      execution: 'effect',
      mappings: [
        { direction: 'input', source: 'order', target: 'request' },
        { direction: 'output', target: 'receipt' },
      ],
      effectPolicy: { recovery: 'reconcile', maxAttempts: 3, maxReconcileAttempts: 2 },
    },
  },
}
describe('Inspector declared behavior', () => {
  it('shows only configured effect recovery facts and maps actual input/output declarations', () => {
    const summary = describeNodeBehavior(node)
    expect(summary.kind).toBe('studio.effectBehavior')
    expect(summary.facts).toEqual(
      expect.arrayContaining([
        { label: 'studio.component', value: 'payments' },
        { label: 'studio.recovery', value: 'reconcile' },
        { label: 'studio.maxAttempts', value: '3' },
      ])
    )
    expect(declaredMappings(node)).toEqual(node.properties.action!.mappings)
  })
  it('exposes one persistent rename field without changing the declaration', () => {
    const rename = vi.fn()
    render(<NodeBehaviorSummary node={node} onRename={rename} />)
    const field = screen.getByRole('textbox', { name: '节点名称' })
    expect(field).toHaveValue('Charge order')
    fireEvent.change(field, { target: { value: 'Confirm charge' } })
    expect(rename).toHaveBeenCalledWith('Confirm charge')
    expect(node.name).toBe('Charge order')
  })
  it('reads wait outputs and does not invent a source for an omitted mapping', () => {
    const wait: TbbpmNode = {
      ...node,
      type: 'waitTask',
      properties: {
        event: 'reviewed',
        outcomeVariable: 'reviewOutcome',
        waitOutputs: [{ direction: 'output', target: 'result' }],
      },
    }
    expect(describeNodeBehavior(wait).facts).toContainEqual({
      label: 'studio.outcome',
      value: 'reviewOutcome',
    })
    expect(declaredMappings(wait)).toEqual(wait.properties.waitOutputs)
  })
})
