import { fireEvent, screen } from '@testing-library/react'
import { useState } from 'react'
import { describe, expect, it, vi } from 'vitest'

import { generateTbbpmXml } from '@/shared/processes/serialization/tbbpmXmlCodec'
import type { TbbpmProcessDefinition } from '@/shared/processes/types/flowDefinition'
import type { TbbpmNode } from '@/shared/processes/types/tbbpm'
import { renderWithAntd } from '@/test/renderWithAntd'

import { validateDesignerProcess } from '../../validation/designerProcessValidation'
import { LoopPropertiesTab } from '../properties/LoopPropertiesTab'

const view = vi.hoisted(() => ({ nodes: [] as TbbpmNode[] }))
vi.mock('@/app/hooks', () => ({
  useAppSelector: () => view.nodes,
  useAppDispatch: () => vi.fn(),
}))
vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))

describe('optional TBBPM loop index', () => {
  it.each(['while', 'foreach'] as const)(
    'clears the %s index without leaving an unexportable blank declaration',
    (type) => {
      const loop: TbbpmNode = {
        id: 'loop',
        type,
        position: { x: 100, y: 0 },
        properties:
          type === 'while'
            ? { condition: 'false', maxIterations: 1, index: 'iteration' }
            : {
                collection: 'items',
                item: 'item',
                itemType: 'java.lang.String',
                index: 'iteration',
              },
      }
      view.nodes = [
        { id: 'start', type: 'start', position: { x: 0, y: 0 }, properties: {} },
        loop,
        { id: 'end', type: 'end', position: { x: 200, y: 0 }, properties: {} },
        {
          id: 'bodyStart',
          type: 'start',
          parentId: 'loop',
          position: { x: 100, y: 30 },
          properties: {},
        },
        {
          id: 'bodyEnd',
          type: 'end',
          parentId: 'loop',
          position: { x: 200, y: 30 },
          properties: {},
        },
      ]
      let saved = loop
      function Editor() {
        const [value, setValue] = useState(loop)
        saved = value
        return (
          <LoopPropertiesTab
            node={value}
            onUpdate={(_, patch) =>
              setValue((current) => ({
                ...current,
                properties: { ...current.properties, ...patch },
              }))
            }
          />
        )
      }
      renderWithAntd(<Editor />)
      fireEvent.change(screen.getByLabelText('designer.props.node.loop.index'), {
        target: { value: '' },
      })

      const definition: TbbpmProcessDefinition = {
        type: 'TBBPM',
        id: 'optional.index',
        code: 'optional.index',
        name: 'Optional index',
        nodes: view.nodes.map((node) => (node.id === saved.id ? saved : node)),
        variables: [
          { name: 'items', type: 'java.util.List<java.lang.String>', inOutType: 'param' },
        ],
        connections: [
          { id: 'enter', sourceId: 'start', targetId: 'loop' },
          { id: 'leave', sourceId: 'loop', targetId: 'end' },
          { id: 'body', sourceId: 'bodyStart', targetId: 'bodyEnd' },
        ],
      }
      expect(validateDesignerProcess(definition)).toMatchObject({ valid: true, issues: [] })
      expect(generateTbbpmXml(definition)).not.toContain('index=')
    }
  )
})
