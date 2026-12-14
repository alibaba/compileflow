import { Button, Flex, Tag } from 'antd'
import { useTranslation } from 'react-i18next'

import { useAppDispatch } from '@/app/hooks'
import type { ProcessConnection } from '@/shared/processes/types/flowDefinition'

import { setBpmnDefaultConnection, updateConnection } from '../../store/editorSlice'

interface BranchDefaultProps {
  edge: ProcessConnection
  expectedScope: string | null
  defaultBranch: boolean
  otherDefault: boolean
  bpmn?: boolean
}

/** Empty text is an unfinished expression. Only an explicit action removes the condition. */
export function BranchDefaultControl({
  edge,
  expectedScope,
  defaultBranch,
  otherDefault,
  bpmn = false,
}: BranchDefaultProps) {
  const dispatch = useAppDispatch()
  const { t } = useTranslation()
  const change = (makeDefault: boolean) => {
    if (bpmn) {
      dispatch(
        setBpmnDefaultConnection({
          nodeId: edge.sourceId,
          connectionId: makeDefault ? edge.id : undefined,
          expectedScope,
        })
      )
    } else {
      dispatch(
        updateConnection({
          id: edge.id,
          expectedScope,
          updates: { condition: makeDefault ? undefined : '' },
        })
      )
    }
  }
  if (defaultBranch) {
    return (
      <Flex align="center" gap={4} wrap>
        <Tag color="blue">{t('designer.edge.defaultBranch')}</Tag>
        <Button size="small" onClick={() => change(false)}>
          {t('designer.edge.useCondition')}
        </Button>
        {edge.condition !== undefined && (
          <Button size="small" onClick={() => change(true)}>
            {t('designer.edge.removeCondition')}
          </Button>
        )}
      </Flex>
    )
  }
  if (otherDefault) return null
  return (
    <Button size="small" onClick={() => change(true)}>
      {t('designer.edge.makeDefault')}
    </Button>
  )
}
