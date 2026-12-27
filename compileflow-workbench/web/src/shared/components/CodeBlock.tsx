import { CheckOutlined, CopyOutlined, DownloadOutlined } from '@ant-design/icons'
import { App, Button, Tag } from 'antd'
import React, { useEffect, useId, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import oneLight from 'react-syntax-highlighter/dist/esm/styles/prism/one-light'
import vscDarkPlus from 'react-syntax-highlighter/dist/esm/styles/prism/vsc-dark-plus'

import { useTheme } from '../contexts/ThemeContext'

import blockStyles from './CodeBlock.module.css'
import SyntaxHighlighter from './syntaxHighlighter'

interface CodeBlockProps {
  code: string
  language?: string
  filename?: string
  copyLabel?: string
  downloadable?: boolean
  showLineNumbers?: boolean
  maxHeight?: number | string
}

const LANGUAGE_LABELS: Record<string, string> = {
  xml: 'XML',
  bpmn: 'BPMN',
  json: 'JSON',
  java: 'Java',
  javascript: 'JavaScript',
  typescript: 'TypeScript',
  sql: 'SQL',
  yaml: 'YAML',
  bash: 'Bash',
}

const LANGUAGE_EXTENSIONS: Record<string, string> = {
  xml: 'xml',
  bpmn: 'bpmn',
  json: 'json',
  java: 'java',
  javascript: 'js',
  typescript: 'ts',
  sql: 'sql',
  yaml: 'yaml',
  bash: 'sh',
}

const LANGUAGE_TAG_STYLE: React.CSSProperties = {
  margin: 0,
  fontFamily: 'var(--font-family-code)',
  fontSize: 11,
  flexShrink: 0,
}

interface CodeBlockThemeStyles {
  headerBg: string
  headerBorder: string
  filenameColor: string
  actionColor: string
  actionColorCopied: string
  lineNumberColor: string
  tagColor: 'blue' | 'default'
}

function codeBlockThemeStyles(isDark: boolean): CodeBlockThemeStyles {
  return {
    headerBg: isDark ? '#1e1e1e' : '#f3f4f6',
    headerBorder: isDark ? 'rgba(255,255,255,0.1)' : 'rgba(0,0,0,0.08)',
    filenameColor: isDark ? '#9cdcfe' : 'var(--primary-600)',
    actionColor: isDark ? 'rgba(255,255,255,0.65)' : 'var(--text-secondary)',
    actionColorCopied: isDark ? '#73d13d' : 'var(--success-main)',
    lineNumberColor: isDark ? '#a2aab9' : '#656d7b',
    tagColor: isDark ? 'blue' : 'default',
  }
}

function formatMaxHeight(maxHeight: number | string): string {
  return typeof maxHeight === 'number' ? `${maxHeight}px` : maxHeight
}

function downloadCodeFile(code: string, filename: string) {
  const url = URL.createObjectURL(new Blob([code], { type: 'text/plain' }))
  const anchor = document.createElement('a')
  anchor.href = url
  anchor.download = filename
  document.body.appendChild(anchor)
  try {
    anchor.click()
  } finally {
    anchor.remove()
    URL.revokeObjectURL(url)
  }
}

const CodeBlock: React.FC<CodeBlockProps> = ({
  code,
  language = 'xml',
  filename,
  copyLabel,
  downloadable = true,
  showLineNumbers = true,
  maxHeight = '600px',
}) => {
  const { message } = App.useApp()
  const [copiedCode, setCopiedCode] = useState<string | null>(null)
  const copied = copiedCode === code
  const feedbackId = useId()
  const copyAttempt = useRef(0)
  const { t } = useTranslation()
  const { theme } = useTheme()
  const copiedTimer = useRef<number | undefined>(undefined)
  const isDark = theme === 'dark'
  const styles = codeBlockThemeStyles(isDark)

  useEffect(
    () => () => {
      copyAttempt.current += 1
      if (copiedTimer.current !== undefined) clearTimeout(copiedTimer.current)
    },
    []
  )

  const handleCopy = async () => {
    const attempt = ++copyAttempt.current
    const key = `${feedbackId}-copy`
    try {
      await navigator.clipboard.writeText(code)
      if (attempt !== copyAttempt.current) return
      setCopiedCode(code)
      message.success({ key, content: t('code.copySuccess') })
      if (copiedTimer.current !== undefined) clearTimeout(copiedTimer.current)
      copiedTimer.current = window.setTimeout(() => {
        copiedTimer.current = undefined
        setCopiedCode(null)
      }, 2000)
    } catch {
      if (attempt !== copyAttempt.current) return
      setCopiedCode(null)
      message.error({ key, content: t('code.copyFailed') })
    }
  }

  const handleDownload = () => {
    downloadCodeFile(
      code,
      filename || `code.${LANGUAGE_EXTENSIONS[language.toLowerCase()] || 'txt'}`
    )
    message.success({ key: `${feedbackId}-download`, content: t('code.downloadSuccess') })
  }

  const langLabel = LANGUAGE_LABELS[language.toLowerCase()] || language.toUpperCase()

  return (
    <div
      className={blockStyles.block}
      style={{
        position: 'relative',
        borderRadius: 'var(--radius-lg)',
        overflow: 'hidden',
        border: `1px solid ${styles.headerBorder}`,
      }}
    >
      <div
        style={{
          display: 'flex',
          flexWrap: 'wrap',
          justifyContent: 'space-between',
          alignItems: 'center',
          padding: 'var(--spacing-2) var(--spacing-3)',
          background: styles.headerBg,
          borderBottom: `1px solid ${styles.headerBorder}`,
          gap: 'var(--spacing-2)',
        }}
      >
        <div className={blockStyles.identity}>
          <Tag color={styles.tagColor} style={LANGUAGE_TAG_STYLE}>
            {langLabel}
          </Tag>
          {filename && (
            <span
              title={filename}
              style={{
                color: styles.filenameColor,
                fontSize: 'var(--font-size-sm)',
                fontWeight: 'var(--font-weight-medium)',
                fontFamily: 'var(--font-family-code)',
                overflow: 'hidden',
                textOverflow: 'ellipsis',
                whiteSpace: 'nowrap',
              }}
            >
              {filename}
            </span>
          )}
        </div>

        <div className={blockStyles.actions}>
          <Button
            type="text"
            icon={copied ? <CheckOutlined aria-hidden /> : <CopyOutlined aria-hidden />}
            aria-label={copyLabel ?? t('code.copy')}
            onClick={() => void handleCopy()}
            style={{ color: copied ? styles.actionColorCopied : styles.actionColor }}
          >
            {copyLabel ?? t('code.copy')}
          </Button>
          {downloadable && (
            <Button
              type="text"
              icon={<DownloadOutlined aria-hidden />}
              aria-label={t('code.download')}
              onClick={handleDownload}
              style={{ color: styles.actionColor }}
            >
              {t('code.download')}
            </Button>
          )}
        </div>
      </div>

      <SyntaxHighlighter
        language={language}
        tabIndex={0}
        role="region"
        aria-label={filename || langLabel}
        style={{
          ...(isDark ? vscDarkPlus : oneLight),
          linenumber: { color: styles.lineNumberColor, fontStyle: 'normal' },
        }}
        showLineNumbers={showLineNumbers}
        customStyle={{
          margin: 0,
          borderRadius: 0,
          maxHeight: formatMaxHeight(maxHeight),
          fontSize: 'var(--font-size-sm)',
        }}
        lineNumberStyle={{
          minWidth: '3em',
          paddingRight: '1em',
          userSelect: 'none',
        }}
      >
        {code}
      </SyntaxHighlighter>
    </div>
  )
}

export default CodeBlock
