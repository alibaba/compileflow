import { fireEvent, render, screen, waitFor } from '@testing-library/react'
import { vi } from 'vitest'

import { DEFAULT_BPMN_XML, DEFAULT_BPMN_WITH_EVENTS_XML } from '@/shared/processes/bpmnTemplates'
import { DEFAULT_TBBPM_WITH_NODES_XML } from '@/shared/processes/tbbpmTemplates'
import { renderWithApp } from '@/test/renderWithApp'

import { parseTbbpmXml } from '../../serialization/tbbpmXmlCodec'
import type { TbbpmConnection } from '../../types/tbbpm'
import { diagramEdgePoints, FlowDiagram, FlowPreview, projectFlowPreview } from '../FlowPreview'

describe('document flow preview', () => {
  it('projects the same actual nodes and connections as the canonical XML codec', () => {
    const parsed = parseTbbpmXml(DEFAULT_TBBPM_WITH_NODES_XML)
    expect(parsed.success).toBe(true)
    const graph = projectFlowPreview(parsed.data!)
    expect(graph?.nodes.map((node) => node.id)).toEqual(parsed.data!.nodes.map((node) => node.id))
    expect(graph?.edges).toHaveLength(parsed.data!.connections.length)
  })

  it('preserves authored ports, bend coordinates, and branch labels in the runtime diagram', () => {
    const definition = parseTbbpmXml(DEFAULT_TBBPM_WITH_NODES_XML).data!
    const edge = {
      ...definition.connections[0],
      sourcePort: 'top',
      targetPort: 'bottom',
      waypoints: [
        { x: -300, y: -400 },
        { x: 400, y: -400 },
      ],
      name: 'Approved',
      condition: 'approved == true',
    }
    const graph = projectFlowPreview({ ...definition, connections: [edge] })!
    expect(graph.edges[0]).toMatchObject({
      sourcePort: edge.sourcePort,
      targetPort: edge.targetPort,
      waypoints: edge.waypoints,
      name: edge.name,
      condition: edge.condition,
    })
    expect(graph.viewBox.split(' ').map(Number)[0]).toBeLessThan(-300)
    const source = graph.nodes.find((node) => node.id === edge.sourceId)!
    const target = graph.nodes.find((node) => node.id === edge.targetId)!
    expect(diagramEdgePoints(edge, source, target)).toEqual([
      { x: source.x + source.width / 2, y: source.y },
      ...edge.waypoints,
      { x: target.x + target.width / 2, y: target.y + target.height },
    ])
    const { container } = render(renderWithApp(<FlowDiagram graph={graph} showEdgeLabels />))
    expect(container.querySelector('[data-connection-id]')?.getAttribute('d')).toContain(
      'L -300 -400 L 400 -400'
    )
    expect(container.querySelector('[data-connection-id] title')).toHaveTextContent(
      'approved == true'
    )
    expect(container.querySelector('svg > text')).toHaveTextContent('Approved')
  })

  it('projects only the selected node and actual immediate neighbors within its scope', () => {
    const parsed = parseTbbpmXml(DEFAULT_TBBPM_WITH_NODES_XML).data!
    const focus = parsed.nodes[1]!
    const extra = Array.from({ length: 110 }, (_, index) => ({
      ...focus,
      id: 'extra-' + index,
      position: { x: index * 250, y: 400 },
    }))
    const large = { ...parsed, nodes: [...parsed.nodes, ...extra] }
    expect(projectFlowPreview(large, null)).toBeNull()
    const graph = projectFlowPreview(large, null, focus.id)!
    expect(graph.nodes.map((node) => node.id)).toEqual(parsed.nodes.map((node) => node.id))
    expect(graph.edges).toEqual(projectFlowPreview(parsed, null)!.edges)
    expect(graph.viewBox).toBe(projectFlowPreview(parsed, null)!.viewBox)
    expect(projectFlowPreview(large, null, 'missing')).toBeNull()
    expect(projectFlowPreview(large, 'another-scope', focus.id)).toBeNull()
    expect(
      projectFlowPreview({ ...large, nodes: [...large.nodes, focus] }, null, focus.id)
    ).toBeNull()
    expect(
      projectFlowPreview(
        {
          ...large,
          connections: [...large.connections, { ...large.connections[0]!, targetId: 'missing' }],
        },
        null,
        focus.id
      )
    ).toBeNull()
  })

  it('keeps an oversized fan-out neighborhood bounded and never invents edges', () => {
    const flow = parseTbbpmXml(DEFAULT_TBBPM_WITH_NODES_XML).data!
    const focus = flow.nodes[1]
    const neighbors = Array.from({ length: 140 }, (_, i) => ({
      ...focus,
      id: 'branch-' + i,
      position: { x: 300 + (i % 10) * 200, y: 300 + Math.floor(i / 10) * 100 },
    }))
    const edges = neighbors.map((node, i): TbbpmConnection => ({
      id: 'branch-flow-' + i,
      sourceId: focus.id,
      targetId: node.id,
      condition: 'index == ' + i,
    }))
    const definition = {
      ...flow,
      nodes: [...flow.nodes, ...neighbors],
      connections: [...flow.connections, ...edges],
    }
    const before = structuredClone(definition)
    const graph = projectFlowPreview(definition, null, focus.id)!
    expect(graph.nodes.length).toBeLessThanOrEqual(100)
    expect(graph.edges.length).toBeLessThanOrEqual(200)
    expect(graph.nodes.some((node) => node.id === focus.id)).toBe(true)
    const actual = new Map(definition.connections.map((edge) => [edge.id, edge]))
    for (const edge of graph.edges) {
      const original = actual.get(edge.id)!
      expect(original).toBeDefined()
      // Compare every projected connection field, not legacy XML-only attributes.
      expect(edge).toEqual({
        id: original.id,
        sourceId: original.sourceId,
        targetId: original.targetId,
        sourcePort: original.sourcePort,
        targetPort: original.targetPort,
        waypoints: original.waypoints,
        name: original.name,
        condition: original.condition,
      })
      expect(graph.nodes.some((node) => node.id === edge.sourceId)).toBe(true)
      expect(graph.nodes.some((node) => node.id === edge.targetId)).toBe(true)
    }
    expect(definition).toEqual(before)
    expect(
      projectFlowPreview(definition, null, neighbors[139].id)?.nodes.map((node) => node.id)
    ).toContain(neighbors[139].id)
  })

  it('fails closed for nonfinite or excessive geometry', () => {
    const parsed = parseTbbpmXml(DEFAULT_TBBPM_WITH_NODES_XML).data!
    expect(
      projectFlowPreview({
        ...parsed,
        nodes: [...parsed.nodes, ...Array.from({ length: 101 }, () => parsed.nodes[0])],
      })
    ).toBeNull()
    expect(
      projectFlowPreview({
        ...parsed,
        nodes: parsed.nodes.map((node, i) =>
          i === 0 ? { ...node, position: { x: Number.POSITIVE_INFINITY, y: 0 } } : node
        ),
      })
    ).toBeNull()
  })

  it('inspects actual node identity and incident connections only when enabled', async () => {
    const onSelect = vi.fn()
    const view = render(
      renderWithApp(<FlowPreview modelType="TBBPM" xml={DEFAULT_TBBPM_WITH_NODES_XML} />)
    )
    await waitFor(() =>
      expect(view.container.querySelector('[data-flow-preview]')).toHaveAttribute(
        'data-flow-preview',
        'ready'
      )
    )
    expect(screen.queryByRole('button', { name: 'Build Greeting' })).not.toBeInTheDocument()
    view.rerender(
      renderWithApp(
        <FlowPreview
          modelType="TBBPM"
          xml={DEFAULT_TBBPM_WITH_NODES_XML}
          inspection={{ label: 'Example topology', selectedId: 'buildGreeting', onSelect }}
        />
      )
    )
    const node = await screen.findByRole('button', { name: 'Build Greeting' })
    expect(node).toHaveAttribute('aria-pressed', 'true')
    fireEvent.keyDown(node, { key: 'Enter' })
    expect(onSelect).toHaveBeenCalledExactlyOnceWith({
      id: 'buildGreeting',
      name: 'Build Greeting',
      type: 'scriptTask',
      incoming: 1,
      outgoing: 1,
    })
    view.rerender(
      renderWithApp(
        <FlowPreview
          modelType="BPMN"
          xml={DEFAULT_BPMN_WITH_EVENTS_XML}
          inspection={{ label: 'Example topology', onSelect }}
        />
      )
    )
    expect(screen.queryByRole('button', { name: 'Build Greeting' })).not.toBeInTheDocument()
    await screen.findByRole('button', { name: 'Start' })
  })

  it.each([
    ['TBBPM', DEFAULT_TBBPM_WITH_NODES_XML, 'ready', 3],
    ['BPMN', DEFAULT_BPMN_WITH_EVENTS_XML, 'ready', 2],
    ['BPMN', DEFAULT_BPMN_XML, 'empty', 0],
    ['TBBPM', '<broken>', 'unavailable', 0],
  ] as const)(
    'renders %s %s as %s without inventing nodes',
    async (modelType, xml, state, count) => {
      const { container } = render(renderWithApp(<FlowPreview modelType={modelType} xml={xml} />))
      await waitFor(() =>
        expect(container.querySelector('[data-flow-preview]')).toHaveAttribute(
          'data-flow-preview',
          state
        )
      )
      expect(container.querySelectorAll('[data-flow-preview="ready"] svg > g')).toHaveLength(count)
    }
  )
})
