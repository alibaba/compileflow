import { fireEvent, render, screen, within } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'

import * as validation from '@/authoring/designer/validation/designerProcessValidation'
import { ValidationLevel } from '@/authoring/designer/validation/ProcessTopologyValidator'
import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'

import ValidationResultPanel from '../ValidationResultPanel'

vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))
const flow: UnifiedProcessDefinition = {
  id: 'flow',
  code: 'flow',
  name: 'Flow',
  type: 'TBBPM',
  nodes: [],
  connections: [],
}

describe('validation result ownership', () => {
  it('paginates each severity independently and resets pages on validation', () => {
    const errors = Array.from({ length: 65 }, (_, i) => ({
      type: 'property' as const,
      level: ValidationLevel.ERROR,
      code: 'missingAction',
      nodeIds: ['error-' + i],
    }))
    const warnings = Array.from({ length: 35 }, (_, i) => ({
      type: 'isolated' as const,
      level: ValidationLevel.WARNING,
      nodeIds: ['warning-' + i],
    }))
    const validate = vi.spyOn(validation, 'validateDesignerProcess').mockReturnValue({
      valid: false,
      issues: [...errors, ...warnings],
      errorCount: errors.length,
      warningCount: warnings.length,
      infoCount: 0,
    })
    try {
      const onHighlightNodes = vi.fn()
      const view = render(
        <ValidationResultPanel flowDefinition={flow} onHighlightNodes={onHighlightNodes} />
      )
      const errorPager = within(screen.getByRole('group', { name: 'designer.validation.errors' }))
      const warningPager = within(
        screen.getByRole('group', { name: 'designer.validation.warnings' })
      )
      const refs = () =>
        [...view.container.querySelectorAll('.issue-nodes .ant-tag')].map((tag) => tag.textContent)

      expect(refs()).toHaveLength(60)
      expect(refs()).toContain('error-0')
      expect(refs()).not.toContain('error-30')
      expect(errorPager.getByRole('button', { name: 'common.previousPage' })).toBeDisabled()
      fireEvent.click(errorPager.getByRole('button', { name: 'common.nextPage' }))
      expect(refs()).toContain('error-30')
      expect(refs()).not.toContain('error-0')
      expect(refs()).toContain('warning-0')
      fireEvent.click(errorPager.getByRole('button', { name: 'common.nextPage' }))
      expect(refs()).toContain('error-64')
      expect(refs()).toHaveLength(35)
      expect(errorPager.getByRole('button', { name: 'common.nextPage' })).toBeDisabled()
      fireEvent.click(screen.getByText('error-64').closest('.validation-issue-item')!)
      expect(onHighlightNodes).toHaveBeenLastCalledWith(['error-64'])
      fireEvent.click(warningPager.getByRole('button', { name: 'common.nextPage' }))
      expect(refs()).toHaveLength(10)
      expect(refs()).toContain('warning-34')
      expect(refs()).toContain('error-64')
      fireEvent.click(screen.getByRole('button', { name: /designer\.validation\.revalidate/ }))
      expect(refs()).toHaveLength(60)
      expect(refs()).toContain('error-0')
      expect(refs()).toContain('warning-0')
      expect(errorPager.getByRole('button', { name: 'common.previousPage' })).toBeDisabled()
    } finally {
      validate.mockRestore()
    }
  })

  it('clears obsolete results when the document disappears', () => {
    const view = render(<ValidationResultPanel flowDefinition={flow} />)
    view.rerender(<ValidationResultPanel flowDefinition={null} />)
    expect(screen.getByText('designer.validation.notRun')).toBeInTheDocument()
  })
  it('does not present missing start/end as actionable canvas targets', () => {
    const nodes = vi.fn()
    const edges = vi.fn()
    const locate = vi.fn()
    const view = render(
      <ValidationResultPanel
        flowDefinition={flow}
        onHighlightNodes={nodes}
        onHighlightConnections={edges}
        onLocateIssue={locate}
      />
    )
    nodes.mockClear()
    edges.mockClear()
    const issues = view.container.querySelectorAll('.validation-issue-item')
    expect(issues).toHaveLength(2)
    for (const issue of issues) {
      expect(issue).not.toHaveAttribute('role', 'button')
      expect(issue).not.toHaveAttribute('tabindex')
      fireEvent.click(issue)
      fireEvent.keyDown(issue, { key: 'Enter' })
    }
    expect(nodes).not.toHaveBeenCalled()
    expect(edges).not.toHaveBeenCalled()
    expect(locate).not.toHaveBeenCalled()
  })

  it('locates edge-only issues, clears other highlights and resets location on revalidation', () => {
    const validate = vi.spyOn(validation, 'validateDesignerProcess').mockReturnValue({
      valid: false,
      issues: [
        {
          type: 'property',
          level: ValidationLevel.ERROR,
          code: 'missingAction',
          nodeIds: ['node'],
        },
        {
          type: 'property',
          level: ValidationLevel.ERROR,
          code: 'condition.directMutation',
          nodeIds: [],
          connectionIds: ['edge'],
        },
      ],
      errorCount: 2,
      warningCount: 0,
      infoCount: 0,
    })
    try {
      const nodes = vi.fn()
      const edges = vi.fn()
      const locate = vi.fn()
      const inspect = vi.fn()
      render(
        <ValidationResultPanel
          flowDefinition={flow}
          onHighlightNodes={nodes}
          onHighlightConnections={edges}
          onLocateIssue={locate}
          onInspectConnection={inspect}
        />
      )
      const node = screen.getByText('node').closest('.validation-issue-item')!
      const edge = screen.getByText('edge').closest('.validation-issue-item')!
      fireEvent.keyDown(node, { key: 'Enter' })
      expect(nodes).toHaveBeenLastCalledWith(['node'])
      expect(edges).toHaveBeenLastCalledWith([])
      fireEvent.keyDown(edge, { key: ' ' })
      expect(nodes).toHaveBeenLastCalledWith([])
      expect(edges).toHaveBeenLastCalledWith(['edge'], true)
      expect(locate).toHaveBeenCalledTimes(2)
      fireEvent.click(screen.getByRole('button', { name: /designer\.validation\.revalidate/ }))
      expect(nodes).toHaveBeenLastCalledWith([])
      expect(edges).toHaveBeenLastCalledWith([])
      expect(locate).toHaveBeenCalledTimes(2)
      const inspectButton = screen.getByRole('button', { name: 'designer.edge.title' })
      expect(inspectButton.closest('.validation-issue-item')).toBeNull()
      fireEvent.click(inspectButton)
      expect(inspect).toHaveBeenCalledExactlyOnceWith('edge')
      expect(locate).toHaveBeenCalledTimes(2)
    } finally {
      validate.mockRestore()
    }
  })
})
