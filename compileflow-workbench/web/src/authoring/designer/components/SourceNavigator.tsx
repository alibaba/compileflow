import { AimOutlined, CodeOutlined } from '@ant-design/icons'
import type { OnMount } from '@monaco-editor/react'
import { Button, Select } from 'antd'
import { useEffect, useMemo } from 'react'
import { useTranslation } from 'react-i18next'

import { nodeDisplayLabel } from '@/shared/processes/presentation/useNodeDisplayLabel'
import type { ProcessNode } from '@/shared/processes/types/flowDefinition'

import { sourceLines } from '../canvas/sourceLines'

export interface SourceNavigation {
  nodes: readonly ProcessNode[]
  selectedId: string | null
  locate: (id: string) => void
}

export function SourceNavigator({
  navigation: { nodes, selectedId, locate },
  xml,
  instance,
}: {
  navigation: SourceNavigation
  xml: string
  instance?: Parameters<OnMount>
}) {
  const { t } = useTranslation()
  const { byLine, byId } = useMemo(() => sourceLines(xml, nodes), [nodes, xml])
  const activeLine = selectedId ? byId.get(selectedId) : undefined
  const options = useMemo(
    () =>
      [...byLine].map(([line, node]) => ({
        value: node.id,
        label: nodeDisplayLabel(t, node.type, node.name) + '  ·  ' + node.id,
        title: 'L' + line + ' · ' + node.id,
      })),
    [byLine, t]
  )

  useEffect(() => {
    if (!instance) return
    const [editor, monaco] = instance
    const markers = editor.createDecorationsCollection(
      [...byLine.keys()].map((line) => ({
        range: new monaco.Range(line, 1, line, 1),
        options: {
          glyphMarginClassName: 'studio-source-pin',
          glyphMarginHoverMessage: { value: t('studio.locateSourceNode') },
        },
      }))
    )
    const click = editor.onMouseDown(({ target, event }) => {
      if (target.type !== monaco.editor.MouseTargetType.GUTTER_GLYPH_MARGIN || !event.leftButton)
        return
      const node = target.position && byLine.get(target.position.lineNumber)
      if (node) locate(node.id)
    })
    return () => {
      click.dispose()
      markers.clear()
    }
  }, [byLine, instance, locate, t])

  // Highlight every wrapped row but keep just one gutter pin per declaration.
  // A selection change should not rebuild every marker or move the caret.
  useEffect(() => {
    if (!instance || !activeLine) return
    const [editor, monaco] = instance
    const highlight = editor.createDecorationsCollection([
      {
        range: new monaco.Range(activeLine, 1, activeLine, 1),
        options: { isWholeLine: true, className: 'studio-source-line' },
      },
    ])
    editor.revealLineInCenterIfOutsideViewport(activeLine)
    return () => highlight.clear()
  }, [activeLine, instance])

  if (!options.length) return null
  return (
    <div className="studio-source-nav">
      <CodeOutlined aria-hidden="true" /> XML
      <Select
        aria-label={t('studio.sourceFind')}
        placeholder={t('studio.sourceFind')}
        showSearch={{ optionFilterProp: 'label' }}
        options={options}
        value={activeLine ? selectedId : undefined}
        onSelect={locate}
        size="small"
        style={{ flex: 1, minWidth: 0 }}
        popupMatchSelectWidth
      />
      {activeLine && selectedId && (
        <Button
          icon={<AimOutlined />}
          size="small"
          type="text"
          title={t('studio.locateSourceNode')}
          aria-label={t('studio.locateSourceNode')}
          onClick={() => {
            instance?.[0].revealLineInCenter(activeLine)
            locate(selectedId)
          }}
        >
          L{activeLine}
        </Button>
      )}
    </div>
  )
}
