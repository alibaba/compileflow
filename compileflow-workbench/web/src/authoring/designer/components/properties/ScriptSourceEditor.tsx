import { CodeOutlined, CompressOutlined, ExpandOutlined } from '@ant-design/icons'
import type { OnMount } from '@monaco-editor/react'
import { Button } from 'antd'
import { useCallback, useLayoutEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'

import { MonacoEditor } from '@/shared/components/LazyMonacoEditor'

import styles from './ScriptSourceEditor.module.css'

interface ScriptSourceEditorProps {
  language: string
  value: string
  ariaLabel: string
  onChange: (value: string) => void
}

function editorLanguage(language: string): string {
  return language.trim().toLowerCase() === 'java' ? 'java' : 'plaintext'
}

export function ScriptSourceEditor({
  language,
  value,
  ariaLabel,
  onChange,
}: ScriptSourceEditorProps) {
  const { t } = useTranslation()
  const [expanded, setExpanded] = useState(false)
  const surface = useRef<HTMLDivElement>(null)
  const returning = useRef(false)
  const editorRef = useRef<Parameters<OnMount>[0] | null>(null)
  const valueRef = useRef(value)
  const syncingValue = useRef(false)

  const syncValue = useCallback((nextValue: string) => {
    const editor = editorRef.current
    if (!editor || editor.getValue() === nextValue) return
    const viewState = editor.saveViewState()
    syncingValue.current = true
    try {
      // Document history establishes a text baseline, not another local edit to undo.
      editor.setValue(nextValue)
      if (viewState) editor.restoreViewState(viewState)
    } finally {
      syncingValue.current = false
    }
  }, [])

  useLayoutEffect(() => {
    valueRef.current = value
    syncValue(value)
  }, [syncValue, value])

  const handleMount = useCallback<OnMount>(
    (editor) => {
      editorRef.current = editor
      syncValue(valueRef.current)
      if (surface.current?.popover) editor.focus()
    },
    [syncValue]
  )

  // Promote the same DOM subtree above the clipped inspector. A portal would remount
  // Monaco and discard its local undo stack, selection and scroll position.
  useLayoutEffect(() => {
    if (expanded) surface.current?.showPopover()
    else if (!returning.current) return
    returning.current = false
    const editor = editorRef.current
    if (!editor) return
    editor.layout()
    editor.focus()
    const position = editor.getPosition()
    if (position) editor.revealPositionInCenterIfOutsideViewport(position)
  }, [expanded])

  const collapse = () => {
    returning.current = true
    setExpanded(false)
  }

  return (
    <div className={styles.slot}>
      <div
        ref={surface}
        className={styles.editor}
        popover={expanded ? 'auto' : undefined}
        role={expanded ? 'region' : undefined}
        aria-label={expanded ? ariaLabel : undefined}
        onBlur={(event) => {
          if (
            expanded &&
            event.relatedTarget &&
            !event.currentTarget.contains(event.relatedTarget)
          ) {
            setExpanded(false)
          }
        }}
        onKeyDown={(event) => {
          if (
            !expanded ||
            event.key !== 'Escape' ||
            event.defaultPrevented ||
            event.nativeEvent.isComposing
          )
            return
          event.preventDefault()
          event.stopPropagation()
          collapse()
        }}
        onToggle={(event) => {
          if (event.newState === 'closed') setExpanded(false)
        }}
      >
        <div className={styles.tools}>
          <CodeOutlined aria-hidden="true" />
          <span className={styles.language} title={language}>
            {language.trim() || '—'}
          </span>
          {typeof HTMLElement.prototype.showPopover === 'function' && (
            <Button
              size="small"
              type="text"
              icon={
                expanded ? (
                  <CompressOutlined aria-hidden="true" />
                ) : (
                  <ExpandOutlined aria-hidden="true" />
                )
              }
              aria-expanded={expanded}
              aria-keyshortcuts={expanded ? 'Escape' : undefined}
              onClick={() => (expanded ? collapse() : setExpanded(true))}
            >
              {t(expanded ? 'designer.script.collapse' : 'designer.script.expand')}
              {expanded && <kbd aria-hidden="true">Esc</kbd>}
            </Button>
          )}
        </div>
        <MonacoEditor
          height="100%"
          language={editorLanguage(language)}
          defaultValue={value}
          onMount={handleMount}
          onChange={(nextValue) => {
            if (!syncingValue.current) onChange(nextValue ?? '')
          }}
          options={{
            ariaLabel,
            automaticLayout: true,
            fontSize: expanded ? 15 : 12,
            lineNumbersMinChars: 3,
            padding: { top: 8 },
            minimap: { enabled: false },
            scrollBeyondLastLine: false,
            wordWrap: 'on',
          }}
        />
      </div>
    </div>
  )
}
