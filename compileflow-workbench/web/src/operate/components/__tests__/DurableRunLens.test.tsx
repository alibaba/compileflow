import { render, waitFor, fireEvent, within } from '@testing-library/react'

import type { DurableDefinition, DurableWork } from '@/shared/api/durable'
import { renderWithApp } from '@/test/renderWithApp'

import DurableRunLens from '../DurableRunLens'

const definition: DurableDefinition = {
  runId: '00000000-0000-4000-8000-000000000001',
  namespace: 'default',
  processCode: 'approval',
  version: 'v1',
  modelType: 'TBBPM',
  definitionDigest: 'a'.repeat(64),
  xml: '<bpm code="approval"><start id="start" g="0,0,32,32"><transition to="approval"/></start><waitTask id="approval" name="Review" event="reviewed" g="100,0,150,60"><transition to="end"/></waitTask><end id="end" g="300,0,32,32"/></bpm>',
}
const work = {
  items: [
    {
      kind: 'WAIT',
      waitOccurrence: {
        occurrenceSequence: '9',
        frontierId: 'root',
        elementId: 'approval',
        event: 'reviewed',
        createdAt: '2026-10-13T20:30:00Z',
      },
    } satisfies DurableWork,
  ],
  nextCursor: null,
}
describe('DurableRunLens', () => {
  it('reveals an explicit partial topology for a large scope and retains the exact occurrence', async () => {
    const tasks = Array.from(
      { length: 110 },
      (_, index) => `<autoTask id="task-${index}" g="${index * 200},200,150,60"/>`
    ).join('')
    const largeDefinition = {
      ...definition,
      xml: definition.xml.replace('</bpm>', tasks + '</bpm>'),
    }
    const { container, getByRole, rerender } = render(
      renderWithApp(
        <DurableRunLens definition={largeDefinition} work={work} error={null} loading={false} />
      )
    )
    const graph = () => container.querySelector('[data-testid="durable-lens-graph"]')
    await waitFor(() => expect(graph()).toHaveAttribute('data-topology-view', 'context'))
    expect(graph()?.querySelectorAll('[data-element-id]')).toHaveLength(3)
    expect(graph()?.querySelectorAll('[data-connection-id]')).toHaveLength(2)
    expect(graph()?.querySelector('[data-element-id="approval"]')).toHaveAttribute(
      'data-active',
      'true'
    )
    expect(container).toHaveTextContent('当前作用域共 113 个节点，此图只显示 3 个')
    const list = container.querySelector('[data-testid="lens-occurrence-list"]') as HTMLElement
    fireEvent.click(within(list).getByRole('button', { name: /root/ }))
    rerender(
      renderWithApp(
        <DurableRunLens definition={largeDefinition} work={work} error="failed" loading={false} />
      )
    )
    expect(graph()).toHaveAttribute('data-topology-view', 'context')
    expect(graph()?.querySelectorAll('[data-active="true"]')).toHaveLength(0)
    expect(getByRole('region', { name: '所选节点的运行详情' })).not.toHaveTextContent('reviewed')
  })

  it('makes a large frozen scope navigable even when no active work exists', async () => {
    const extra = Array.from(
      { length: 110 },
      (_, i) =>
        '<autoTask id="neutral-' + i + '" name="Neutral ' + i + '" g="' + i * 200 + ',200,150,60"/>'
    ).join('')
    const largeDefinition = {
      ...definition,
      xml: definition.xml.replace('</bpm>', extra + '</bpm>'),
    }
    const { container, getByRole } = render(
      renderWithApp(
        <DurableRunLens
          definition={largeDefinition}
          work={{ items: [], nextCursor: null }}
          error={null}
          loading={false}
        />
      )
    )
    const picker = await waitFor(() => getByRole('combobox', { name: '在流程图中定位' }))
    expect(picker).toBeInTheDocument()
    expect(container.querySelector('[data-testid="durable-lens-graph"]')).toHaveAttribute(
      'data-topology-view',
      'unavailable'
    )
    expect(container).toHaveTextContent('选择节点，查看附近的连线和节点')
    expect(container.querySelectorAll('[data-active="true"]')).toHaveLength(0)
  })

  it('displays only current confirmed evidence and removes highlights when refresh fails', async () => {
    const { container, rerender } = render(
      renderWithApp(
        <DurableRunLens definition={definition} work={work} error={null} loading={false} />
      )
    )
    const active = () => container.querySelectorAll('[data-active="true"]')
    await waitFor(() => expect(active()).toHaveLength(1))
    expect(active()[0]).toHaveAttribute('data-element-id', 'approval')
    rerender(
      renderWithApp(
        <DurableRunLens definition={definition} work={work} error="read failed" loading={false} />
      )
    )
    await waitFor(() => expect(active()).toHaveLength(0))
    expect(container.querySelectorAll('[data-element-id]')).toHaveLength(3)
  })
  it('selects a distinct occurrence without altering frozen definition geometry', async () => {
    const two = {
      ...work,
      items: [
        ...work.items,
        {
          kind: 'WAIT',
          waitOccurrence: {
            occurrenceSequence: '10',
            frontierId: 'second',
            elementId: 'approval',
            event: 'reviewed',
            createdAt: '2026-10-13T20:30:00Z',
          },
        } satisfies DurableWork,
      ],
    }
    const { container } = render(
      renderWithApp(
        <DurableRunLens definition={definition} work={two} error={null} loading={false} />
      )
    )
    await waitFor(() =>
      expect(
        container.querySelectorAll('[data-testid="lens-occurrence-list"] button[aria-pressed]')
      ).toHaveLength(2)
    )
    const buttons = container.querySelectorAll(
      '[data-testid="lens-occurrence-list"] button[aria-pressed]'
    )
    fireEvent.click(buttons[1])
    expect(buttons[1]).toHaveAttribute('aria-pressed', 'true')
    expect(container.querySelectorAll('[data-active="true"]')).toHaveLength(1)
  })
  it('selects a neutral node with the keyboard without inferring a completed path', async () => {
    const { container, getByRole, rerender } = render(
      renderWithApp(
        <DurableRunLens definition={definition} work={work} error={null} loading={false} />
      )
    )
    await waitFor(() => expect(container.querySelector('[data-element-id="start"]')).not.toBeNull())
    const start = container.querySelector('[data-element-id="start"]')!
    fireEvent.keyDown(start, { key: 'Enter' })
    expect(start).toHaveAttribute('aria-pressed', 'true')
    const details = getByRole('region', { name: '所选节点的运行详情' })
    expect(details).toHaveTextContent('当前页没有此节点的已确认活动实例')
    expect(container.querySelector('[data-element-id="approval"]')).toHaveAttribute(
      'data-active',
      'true'
    )
    const active = container.querySelector('[data-element-id="approval"]')!
    fireEvent.click(active)
    expect(within(details).getByText('reviewed')).toBeInTheDocument()
    rerender(
      renderWithApp(
        <DurableRunLens definition={definition} work={work} error="stale" loading={false} />
      )
    )
    expect(details).not.toHaveTextContent('reviewed')
    expect(container.querySelectorAll('[data-active="true"]')).toHaveLength(0)
  })
  it('shows actual effect recovery evidence including zero attempts and exact revision', async () => {
    const effectWork = {
      items: [
        {
          kind: 'EFFECT',
          effect: {
            elementId: 'approval',
            frontierId: 'f-42',
            occurrenceSequence: '9007199254740993',
            effectId: 'effect-42',
            status: 'UNKNOWN',
            reviewRevision: '9007199254740997',
            readinessCode: 'RECONCILE_ACTION_NOT_READY',
            dispatchAttempts: 1,
            reconcileAttempts: 0,
            reviewReason: 'external verification needed',
            reviewRequiredAt: '2026-12-10T05:00:00Z',
            nextAttemptAt: '2026-12-10T06:00:00Z',
          },
        } satisfies DurableWork,
      ],
      nextCursor: null,
    }
    const onReviewEffect = vi.fn()
    const { getByRole, rerender } = render(
      renderWithApp(
        <DurableRunLens definition={definition} work={effectWork} error={null} loading={false} />
      )
    )
    const detail = await waitFor(() => getByRole('region', { name: '所选节点的运行详情' }))
    for (const value of [
      'effect-42',
      'RECONCILE_ACTION_NOT_READY',
      '9007199254740993',
      '9007199254740997',
      'external verification needed',
      '2026-12-10T06:00:00Z',
    ])
      expect(detail).toHaveTextContent(value)
    expect(within(detail).getByText('0', { exact: true })).toBeInTheDocument()
    expect(within(detail).queryByRole('button', { name: '核实并处置' })).not.toBeInTheDocument()

    rerender(
      renderWithApp(
        <DurableRunLens
          definition={definition}
          work={effectWork}
          error={null}
          loading={false}
          onReviewEffect={onReviewEffect}
        />
      )
    )
    fireEvent.click(within(detail).getByRole('button', { name: '核实并处置' }))
    expect(onReviewEffect).toHaveBeenCalledExactlyOnceWith(effectWork.items[0]!.effect)
    rerender(
      renderWithApp(
        <DurableRunLens
          definition={definition}
          work={effectWork}
          error={null}
          loading
          onReviewEffect={onReviewEffect}
        />
      )
    )
    expect(within(detail).queryByRole('button', { name: '核实并处置' })).not.toBeInTheDocument()
    rerender(
      renderWithApp(
        <DurableRunLens
          definition={definition}
          work={effectWork}
          error="read failed"
          loading={false}
          onReviewEffect={onReviewEffect}
        />
      )
    )
    expect(within(detail).queryByRole('button', { name: '核实并处置' })).not.toBeInTheDocument()
  })
  it('does not substitute another occurrence when the exact selection disappears', async () => {
    const other = {
      kind: 'WAIT',
      waitOccurrence: {
        occurrenceSequence: '10',
        frontierId: 'other-frontier',
        elementId: 'approval',
        event: 'other-event',
        createdAt: '2026-10-13T20:30:00Z',
      },
    } satisfies DurableWork
    const both = { ...work, items: [...work.items, other] }
    const { container, getByRole, rerender } = render(
      renderWithApp(
        <DurableRunLens definition={definition} work={both} error={null} loading={false} />
      )
    )
    const details = await waitFor(() => getByRole('region', { name: '所选节点的运行详情' }))
    const list = container.querySelector('[data-testid="lens-occurrence-list"]')!
    fireEvent.click(within(list as HTMLElement).getByRole('button', { name: /other-frontier/ }))
    expect(details).toHaveTextContent('other-event')
    rerender(
      renderWithApp(
        <DurableRunLens definition={definition} work={work} error={null} loading={false} />
      )
    )
    expect(details).toHaveTextContent('所选实例不在当前页')
    expect(details).not.toHaveTextContent('reviewed')
    expect(details).not.toHaveTextContent('other-event')
    expect(container.querySelector('[data-element-id="approval"]')).toHaveAttribute(
      'data-active',
      'true'
    )
    fireEvent.click(within(list as HTMLElement).getByRole('button', { name: /reviewed/ }))
    expect(details).toHaveTextContent('reviewed')
  })
})
