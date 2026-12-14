import { CodeOutlined, CompressOutlined, ExpandOutlined } from '@ant-design/icons'
import type { OnMount } from '@monaco-editor/react'
import { Button } from 'antd'
import { useCallback, useLayoutEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'

import { MonacoEditor } from '@/shared/components/LazyMonacoEditor'

import { applyPlainScriptEdit, scriptDisplayText, ScriptLineEndings } from './scriptLineEndings'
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

function useScriptModel(
  value: string,
  onChange: ScriptSourceEditorProps['onChange'],
  surface: React.RefObject<HTMLDivElement | null>
) {
  const editorRef = useRef<Parameters<OnMount>[0] | null>(null)
  const valueRef = useRef(value)
  const onChangeRef = useRef(onChange)
  const subscription = useRef<{ dispose(): void } | null>(null)
  const [lineEndings] = useState(() => new ScriptLineEndings())
  const syncingValue = useRef(false)

  const syncValue = useCallback(
    (nextValue: string, initial = false) => {
      const editor = editorRef.current
      const model = editor?.getModel()
      if (!editor || !model) return
      const display = scriptDisplayText(nextValue)
      if (!initial || model.getValue(undefined, true) !== display) {
        const viewState = editor.saveViewState()
        syncingValue.current = true
        try {
          // An external history change replaces the local undo baseline, even for EOL-only changes.
          editor.setValue(display)
          if (viewState) editor.restoreViewState(viewState)
        } finally {
          syncingValue.current = false
        }
      }
      lineEndings.reset(nextValue, model.getAlternativeVersionId())
    },
    [lineEndings]
  )

  useLayoutEffect(() => {
    onChangeRef.current = onChange
    if (valueRef.current === value) return
    valueRef.current = value
    syncValue(value)
  }, [onChange, syncValue, value])

  useLayoutEffect(() => () => subscription.current?.dispose(), [])

  const handleMount = useCallback<OnMount>(
    (editor) => {
      subscription.current?.dispose()
      editorRef.current = editor
      syncValue(valueRef.current, true)
      const model = editor.getModel()
      if (!model) return
      // The editor-level change callback fires before undo restores the alternative
      // version ID. Only the model event exposes the restored version reliably.
      subscription.current = model.onDidChangeContent((event) => {
        if (syncingValue.current) return
        const raw = lineEndings.apply(
          model.getValue(undefined, true),
          event,
          model.getAlternativeVersionId()
        )
        valueRef.current = raw
        onChangeRef.current(raw)
      })
      if (surface.current?.popover) editor.focus()
    },
    [lineEndings, surface, syncValue]
  )

  return { editorRef, handleMount }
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
  const { editorRef, handleMount } = useScriptModel(value, onChange, surface)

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
          defaultValue={scriptDisplayText(value)}
          onMount={handleMount}
          onChange={(text) => {
            // After mount only the model listener knows the undo version and original EOLs.
            if (!editorRef.current) onChange(applyPlainScriptEdit(value, text))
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
