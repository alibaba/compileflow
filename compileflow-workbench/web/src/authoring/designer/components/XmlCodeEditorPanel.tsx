import { Alert, Button, Space } from 'antd'
import { useTranslation } from 'react-i18next'

import { MonacoEditor } from '@/shared/components/LazyMonacoEditor'

import type { useXmlDraft } from '../hooks/useXmlDraft'

import './XmlCodeEditorPanel.css'

export interface XmlCodeEditorPanelProps {
  editor: ReturnType<typeof useXmlDraft>
}

export function XmlCodeEditorPanel({ editor }: XmlCodeEditorPanelProps) {
  const { t } = useTranslation()
  const { draft, isDirty, isConflicted, error, handleChange, handleApply, handleReset } = editor

  return (
    <div className="xml-code-editor-panel">
      {isConflicted && (
        <Alert
          type="warning"
          showIcon
          className="xml-code-editor-hint"
          title={t('designer.xmlEditor.conflictTitle')}
          description={t('designer.xmlEditor.conflictHint')}
        />
      )}
      {isDirty && !isConflicted && (
        <Alert
          type="info"
          showIcon
          className="xml-code-editor-hint"
          title={t('designer.xmlEditor.dirtyHint')}
        />
      )}
      {error && (
        <Alert
          type="error"
          showIcon
          closable
          className="xml-code-editor-error"
          title={t('designer.xmlEditor.parseError')}
          description={error}
          onClose={editor.clearError}
        />
      )}
      <div
        className="xml-code-editor-body"
        role="region"
        aria-label={t('designer.xmlEditor.editorRegion')}
      >
        <MonacoEditor
          language="xml"
          value={draft}
          height="100%"
          options={{
            ariaLabel: t('designer.xmlEditor.editorRegion'),
            minimap: { enabled: false },
            scrollBeyondLastLine: false,
          }}
          onChange={handleChange}
        />
      </div>
      <div className="xml-code-editor-toolbar">
        <Space wrap>
          <Button
            size="small"
            onClick={handleReset}
            disabled={!isDirty}
            aria-label={t(
              isConflicted ? 'designer.xmlEditor.keepCanvas' : 'designer.xmlEditor.reset'
            )}
          >
            {t(isConflicted ? 'designer.xmlEditor.keepCanvas' : 'designer.xmlEditor.reset')}
          </Button>
          <Button
            type="primary"
            size="small"
            onClick={handleApply}
            disabled={!isDirty || isConflicted}
            aria-label={t('designer.xmlEditor.apply')}
          >
            {t('designer.xmlEditor.apply')}
          </Button>
          {isConflicted && (
            <Button size="small" danger onClick={editor.handleOverwrite}>
              {t('designer.xmlEditor.overwrite')}
            </Button>
          )}
        </Space>
      </div>
    </div>
  )
}
