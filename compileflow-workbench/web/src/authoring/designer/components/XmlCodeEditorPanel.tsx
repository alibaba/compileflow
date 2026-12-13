import type { OnMount } from '@monaco-editor/react'
import { Alert, Button, Space } from 'antd'
import { useState } from 'react'
import { useTranslation } from 'react-i18next'

import { MonacoEditor } from '@/shared/components/LazyMonacoEditor'

import type { useXmlDraft } from '../hooks/useXmlDraft'

import { SourceNavigator, type SourceNavigation } from './SourceNavigator'

import './XmlCodeEditorPanel.css'

export interface XmlCodeEditorPanelProps {
  editor: ReturnType<typeof useXmlDraft>
  navigation?: SourceNavigation
}

export function XmlCodeEditorPanel({ editor, navigation }: XmlCodeEditorPanelProps) {
  const [instance, setInstance] = useState<Parameters<OnMount>>()
  const { t } = useTranslation()
  const { draft, isDirty, isConflicted, error, handleChange, handleApply, handleReset } = editor

  return (
    <div className="xml-code-editor-panel">
      {navigation && !isDirty && (
        <SourceNavigator navigation={navigation} instance={instance} xml={draft} />
      )}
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
          onMount={(editor, monaco) => setInstance([editor, monaco])}
          value={draft}
          height="100%"
          options={{
            ariaLabel: t('designer.xmlEditor.editorRegion'),
            minimap: { enabled: false },
            scrollBeyondLastLine: false,
            lineNumbersMinChars: 3,
            glyphMargin: true,
            padding: { top: 10, bottom: 10 },
            wordWrap: 'on',
            wrappingIndent: 'indent',
            fontSize: 13,
            lineHeight: 22,
            stickyScroll: { enabled: false },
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
