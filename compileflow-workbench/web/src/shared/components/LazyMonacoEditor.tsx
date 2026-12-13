import type { EditorProps, OnMount } from '@monaco-editor/react'
import { useEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'

import { useTheme } from '@/shared/contexts/ThemeContext'
import { getLoadedMonacoEditor, loadMonacoEditor } from '@/shared/monaco/loadMonacoEditor'

import styles from './LazyMonacoEditor.module.css'

export { preloadMonacoEditor } from '@/shared/monaco/loadMonacoEditor'

type MonacoEditorProps = Pick<
  EditorProps,
  'height' | 'language' | 'options' | 'onMount' | 'theme'
> &
  ({ value: string; defaultValue?: never } | { value?: never; defaultValue: string }) & {
    onChange: (value: string) => void
  }

type TextSelection = {
  start: number
  end: number
  direction: 'forward' | 'backward' | 'none'
}

/**
 * The caller owns the document. The plain editor and Monaco never hold separate
 * drafts. Once a user focuses the plain editor, switching is explicit so a
 * late download cannot interrupt typing, selection, IME, or native undo.
 */
export function MonacoEditor({
  height,
  language,
  options,
  value,
  defaultValue,
  onChange,
  onMount,
  theme,
}: MonacoEditorProps) {
  const { theme: appTheme } = useTheme()
  const { t } = useTranslation()
  const [Editor, setEditor] = useState(getLoadedMonacoEditor)
  const [failed, setFailed] = useState(false)
  const [keepPlainEditor, setKeepPlainEditor] = useState(false)
  const plainEditor = useRef<HTMLTextAreaElement>(null)
  const selection = useRef<TextSelection | null>(null)

  useEffect(() => {
    if (Editor || failed) return
    let active = true
    void loadMonacoEditor().then(
      (component) => {
        if (active) setEditor(() => component)
      },
      () => {
        if (active) setFailed(true)
      }
    )
    return () => {
      active = false
    }
  }, [Editor, failed])

  const handleMount: OnMount = (editor, monaco) => {
    // Script editors synchronize document history before the old selection is restored.
    onMount?.(editor, monaco)
    const saved = selection.current
    const model = saved && editor.getModel()
    if (saved && model) {
      const start = model.getPositionAt(saved.start)
      const end = model.getPositionAt(saved.end)
      const [anchor, active] = saved.direction === 'backward' ? [end, start] : [start, end]
      editor.setSelection(
        new monaco.Selection(anchor.lineNumber, anchor.column, active.lineNumber, active.column)
      )
      editor.revealPositionInCenterIfOutsideViewport(active)
      editor.focus()
    }
    selection.current = null
  }

  if (Editor && !keepPlainEditor) {
    return (
      <Editor
        height={height}
        language={language}
        options={options}
        theme={theme ?? (appTheme === 'dark' ? 'vs-dark' : 'light')}
        value={value}
        defaultValue={defaultValue}
        onChange={(nextValue) => onChange(nextValue ?? '')}
        onMount={handleMount}
      />
    )
  }

  return (
    <div className={styles.plainEditor} style={{ height: height ?? '100%' }}>
      <div className={styles.statusBar}>
        <span role="status">
          {t(
            failed
              ? 'designer.loading.monacoUnavailable'
              : Editor
                ? 'designer.loading.monacoReady'
                : 'designer.loading.monacoPlain'
          )}
        </span>
        {Editor && (
          <button
            type="button"
            className={styles.switchButton}
            onClick={() => {
              if (plainEditor.current) {
                selection.current = {
                  start: plainEditor.current.selectionStart,
                  end: plainEditor.current.selectionEnd,
                  direction: plainEditor.current.selectionDirection,
                }
              }
              setKeepPlainEditor(false)
            }}
          >
            {t('designer.loading.monacoSwitch')}
          </button>
        )}
      </div>
      <textarea
        ref={plainEditor}
        className={styles.textarea}
        data-testid="plain-code-editor"
        aria-label={options?.ariaLabel}
        spellCheck={false}
        autoCapitalize="off"
        autoCorrect="off"
        wrap={options?.wordWrap === 'on' ? 'soft' : 'off'}
        readOnly={options?.readOnly}
        value={value ?? defaultValue}
        onPointerDown={() => setKeepPlainEditor(true)}
        onFocus={() => setKeepPlainEditor(true)}
        onChange={(event) => {
          setKeepPlainEditor(true)
          onChange(event.target.value)
        }}
      />
    </div>
  )
}
