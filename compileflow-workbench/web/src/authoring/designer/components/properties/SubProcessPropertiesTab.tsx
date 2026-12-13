import { Form, Select } from 'antd'
import { useMemo } from 'react'
import { useTranslation } from 'react-i18next'

import { useAppDispatch, useAppSelector } from '@/app/hooks'
import { isContainerChildCandidate } from '@/shared/processes/types/nodeHierarchy'

import { replaceContainerChildren, selectBpmnNodes } from '../../store/editorSlice'
import type { BpmnNodePropertyTabProps } from '../../types/propertyTabs'

import { BpmnLoopCharacteristicsFields } from './BpmnLoopCharacteristicsFields'
import { PropertiesTabLayout } from './PropertiesTabLayout'

export default function SubProcessPropertiesTab({ node, onUpdate }: BpmnNodePropertyTabProps) {
  const { t } = useTranslation()
  const dispatch = useAppDispatch()
  const nodes = useAppSelector(selectBpmnNodes)
  const properties = node.properties
  const nodesById = useMemo(
    () => new Map(nodes.map((candidate) => [candidate.id, candidate])),
    [nodes]
  )
  const selectedIds = useMemo(
    () =>
      nodes.filter((candidate) => candidate.parentId === node.id).map((candidate) => candidate.id),
    [node.id, nodes]
  )
  const candidates = useMemo(
    () => nodes.filter((candidate) => isContainerChildCandidate(node, candidate, nodesById)),
    [node, nodes, nodesById]
  )

  const update = (field: string, value: unknown) => {
    onUpdate(node.id, { [field]: value })
  }

  return (
    <PropertiesTabLayout
      title={t('designer.props.subProcess.body')}
      description={t('designer.props.subProcess.boundaryHint')}
    >
      <Form.Item
        label={t('designer.props.subProcess.children')}
        required
        help={t('designer.props.subProcess.childrenHelp')}
      >
        <Select
          mode="multiple"
          value={selectedIds}
          onChange={(childIds) =>
            dispatch(replaceContainerChildren({ parentId: node.id, childIds }))
          }
          options={candidates.map((candidate) => ({
            value: candidate.id,
            label: `${candidate.name || candidate.id} (${candidate.id})`,
          }))}
          optionFilterProp="label"
          showSearch
          aria-label={t('designer.props.subProcess.children')}
        />
      </Form.Item>
      <BpmnLoopCharacteristicsFields
        value={properties.loopCharacteristics}
        onChange={(loopCharacteristics) => update('loopCharacteristics', loopCharacteristics)}
      />
    </PropertiesTabLayout>
  )
}
