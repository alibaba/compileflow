import { InboxOutlined } from '@ant-design/icons'
import { App, Card, Tabs } from 'antd'
import React, { useCallback, useMemo } from 'react'
import { useTranslation } from 'react-i18next'

import { useAppDispatch, useAppSelector } from '@/app/hooks'
import type { BaseNode, ProcessNode } from '@/shared/processes/types/flowDefinition'

import { selectNodes, updateNode } from '../store/editorSlice'
import { selectNode, selectSelectedNodeId } from '../store/uiSlice'

import { NodeBehaviorSummary } from './NodeBehaviorSummary'
import { NodeComparison } from './NodeComparison'
import { NodeLinks } from './NodeLinks'
import { GeneralPropertiesTab } from './properties/GeneralPropertiesTab'
import { PropertyFinder } from './PropertyFinder'

interface PropertyTabConfig<TNode extends ProcessNode> {
  key: string
  labelKey: string
  component: React.ComponentType<{
    node: TNode
    onUpdate: (nodeId: string, updates: Partial<TNode['properties']>) => void
  }>
}

export interface BasePropertiesPanelProps<TNode extends ProcessNode> {
  /** Accessible name of the properties panel. */
  title: string
  getPropertyConfig: (node: TNode) => PropertyTabConfig<TNode> | null | undefined
  isNode: (node: ProcessNode) => node is TNode
}

function BasePropertiesPanelInner<TNode extends ProcessNode>({
  title,
  getPropertyConfig,
  isNode,
}: BasePropertiesPanelProps<TNode>) {
  const { message } = App.useApp()
  const { t } = useTranslation()
  const dispatch = useAppDispatch()
  const rawNodes = useAppSelector(selectNodes)
  const selectedNodeId = useAppSelector(selectSelectedNodeId)
  const documentRequestId = useAppSelector((state) => state.editor.present.documentRequestId)

  const selectedNode = useMemo<TNode | null>(() => {
    if (!selectedNodeId) return null
    const node = rawNodes.find((candidate) => candidate.id === selectedNodeId)
    return node && isNode(node) ? node : null
  }, [isNode, rawNodes, selectedNodeId])

  const handleUpdate = useCallback(
    (values: Partial<Omit<BaseNode, 'id' | 'type'>>) => {
      if (!selectedNode) return
      try {
        dispatch(updateNode({ id: selectedNode.id, documentRequestId, updates: values }))
      } catch {
        message.error(t('designer.properties.updateFailed'))
      }
    },
    [selectedNode, documentRequestId, dispatch, message, t]
  )

  const handleClose = useCallback(() => {
    dispatch(selectNode(null))
  }, [dispatch])

  if (!selectedNode) {
    return (
      <Card title={title} size="small">
        <div className="properties-panel-empty">
          <InboxOutlined className="properties-panel-empty-icon" />
          <div className="properties-panel-empty-text">{t('designer.properties.selectNode')}</div>
          <div className="properties-panel-empty-hint">
            {t('designer.properties.selectNodeHint')}
          </div>
        </div>
      </Card>
    )
  }

  const propertyConfig = getPropertyConfig(selectedNode)
  const inlineLinks = selectedNode.type === 'parallel' || selectedNode.type.endsWith('Gateway')
  const tabItems: { key: string; label: string; children: React.ReactNode }[] = [
    {
      key: 'general',
      label: t('designer.properties.generalTab'),
      children: (
        <>
          <GeneralPropertiesTab node={selectedNode} onUpdate={handleUpdate} />
          {!propertyConfig && <NodeLinks />}
        </>
      ),
    },
  ]

  if (propertyConfig) {
    const SpecificTabComponent = propertyConfig.component
    tabItems.push({
      key: propertyConfig.key,
      label: t(propertyConfig.labelKey),
      children: (
        <>
          <SpecificTabComponent
            node={selectedNode}
            onUpdate={(nodeId, updates) => {
              if (nodeId !== selectedNode.id) return
              handleUpdate({ properties: updates })
            }}
          />
          {inlineLinks && <NodeLinks />}
        </>
      ),
    })
    if (!inlineLinks && selectedNode.type !== 'note') {
      tabItems.push({ key: 'links', label: t('studio.nodeLinks'), children: <NodeLinks /> })
    }
  }

  return (
    <section
      key={JSON.stringify([documentRequestId, selectedNode.id])}
      className="studio-node-editor"
      aria-label={title}
    >
      <NodeBehaviorSummary
        node={selectedNode}
        onRename={(name) => handleUpdate({ name })}
        comparison={<NodeComparison node={selectedNode} nodes={rawNodes} />}
        onClose={handleClose}
      />
      <Tabs
        tabBarExtraContent={<PropertyFinder />}
        tabBarGutter={0}
        defaultActiveKey={propertyConfig?.key ?? 'general'}
        items={tabItems}
        size="small"
        tabBarStyle={{ marginBottom: 14 }}
      />
    </section>
  )
}

// Wrap with React.memo.  The forwardRef-style naming is needed because the
// generic function can't be passed directly to React.memo without losing type params.
export const BasePropertiesPanel = React.memo(
  BasePropertiesPanelInner
) as typeof BasePropertiesPanelInner
