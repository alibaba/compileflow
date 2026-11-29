import React from 'react'
import { useTranslation } from 'react-i18next'

import { getTbbpmPropertyConfig } from '../config/tbbpmPropertyConfig'
import type { TbbpmNode } from '../types/tbbpm'
import { isTbbpmNode } from '../types/typeGuards'

import { BasePropertiesPanel } from './BasePropertiesPanel'

const TbbpmPropertiesPanel = React.memo(function TbbpmPropertiesPanel() {
  const { t } = useTranslation()
  return (
    <BasePropertiesPanel<TbbpmNode>
      title={t('designer.properties.panel.tbbpm')}
      getPropertyConfig={(node) => getTbbpmPropertyConfig(node.type)}
      isNode={isTbbpmNode}
    />
  )
})

export default TbbpmPropertiesPanel
