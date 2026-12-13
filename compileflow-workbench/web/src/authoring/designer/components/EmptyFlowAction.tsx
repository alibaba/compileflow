import { NodeIndexOutlined } from '@ant-design/icons'
import { Button } from 'antd'
import { useTranslation } from 'react-i18next'

import { useAppDispatch, useAppSelector } from '@/app/hooks'
import { nodeDisplayLabel } from '@/shared/processes/presentation/useNodeDisplayLabel'
import { BPMN_NODE_SIZES } from '@/shared/processes/types/bpmnNodeTypes'
import { TBBPM_NODE_SIZES } from '@/shared/processes/types/tbbpm'

import { useDesignerContext } from '../context'
import { generateId } from '../identifiers'
import { addGraph } from '../store/editorSlice'
import { selectEdge } from '../store/uiSlice'

export function EmptyFlowAction() {
  const { t } = useTranslation()
  const { graphRef } = useDesignerContext()
  const dispatch = useAppDispatch()
  const request = useAppSelector((state) => state.editor.present.documentRequestId)

  const start = () =>
    dispatch((send, read) => {
      const graph = graphRef.current
      const editor = read().editor.present
      const flow = editor.currentProcess
      if (
        !graph ||
        !flow ||
        editor.documentRequestId !== request ||
        editor.isLoading ||
        flow.nodes.length ||
        flow.connections.length
      )
        return
      const { x, y } = graph.getGraphArea().getCenter()
      const bpmn = flow.type === 'BPMN'
      // Leave enough space for an in-line task without moving either endpoint.
      const gap = bpmn ? 130 : 200
      const nodes = [false, true].map((end) => {
        const type = bpmn ? (end ? 'bpmn:EndEvent' : 'bpmn:StartEvent') : end ? 'end' : 'start'
        const size =
          type === 'start' || type === 'end' ? TBBPM_NODE_SIZES[type] : BPMN_NODE_SIZES[type]
        return {
          id: generateId(),
          type,
          name: nodeDisplayLabel(t, type),
          position: {
            x: Math.round(x / 20) * 20 + (end ? gap : -gap) - size.width / 2,
            y: Math.round(y / 20) * 20 - size.height / 2,
          },
          size: { ...size },
          properties: {},
        }
      })
      const edge = { id: generateId('flow'), sourceId: nodes[0].id, targetId: nodes[1].id }
      send(addGraph({ nodes, connections: [edge], messages: [] }))
      send(selectEdge(edge.id))
    })

  return (
    <Button icon={<NodeIndexOutlined />} onClick={start}>
      {t('studio.startFlow')}
    </Button>
  )
}
