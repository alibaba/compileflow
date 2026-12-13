import React from 'react'
import { useTranslation } from 'react-i18next'

import type { BpmnNode } from '@/shared/processes/types/flowDefinition'
import { isBpmnNode } from '@/shared/processes/types/typeGuards'

import { getBpmnPropertyConfig } from '../config/bpmnPropertyConfig'

import { BasePropertiesPanel } from './BasePropertiesPanel'

const BpmnPropertiesPanel = React.memo(function BpmnPropertiesPanel() {
  const { t } = useTranslation()
  return (
    <BasePropertiesPanel<BpmnNode>
      title={t('designer.properties.panel.bpmn')}
      getPropertyConfig={(node) => getBpmnPropertyConfig(node.type)}
      isNode={isBpmnNode}
    />
  )
})

export default BpmnPropertiesPanel
