import { PlusOutlined, UploadOutlined } from '@ant-design/icons'
import { Alert, Button, Input, Space } from 'antd'
import { useLayoutEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'

import {
  type CaseIssue,
  importJavaCases,
  type JavaCase,
  type JavaCaseSource,
  type JavaSuite,
  maxJavaCases,
  prepareJavaCases,
} from './designerJavaExport'
import styles from './DesignerJavaGuide.module.css'
import { DesignerJavaSuite } from './DesignerJavaSuite'

interface CasesProps {
  xml: JavaCaseSource
  currentInput: string | null
}

interface EditorProps {
  params: string[]
  returns: string[]
  cases: JavaCase[]
  index: number
  initial: JavaCase
  onSave: (suite: JavaSuite) => void
  onCancel: () => void
}

type CaseErrorCode = CaseIssue | 'invalidCases'

function CaseError({ issue }: { issue: CaseErrorCode }) {
  const { t } = useTranslation()
  const message = {
    caseCount: t('standalone.designerJava.caseCount'),
    invalidName: t('standalone.designerJava.invalidName'),
    invalidInput: t('standalone.designerJava.invalidInput'),
    invalidExpected: t('standalone.designerJava.invalidExpected'),
    casesTooLarge: t('standalone.designerJava.casesTooLarge'),
    invalidCases: t('standalone.designerJava.invalidCases'),
  }[issue]
  return <Alert type="error" showIcon title={message} />
}

function CaseEditor({ params, returns, cases, index, initial, onSave, onCancel }: EditorProps) {
  const { t } = useTranslation()
  const [draft, setDraft] = useState(initial)
  const [issue, setIssue] = useState<CaseErrorCode | null>(null)
  const change = (patch: Partial<JavaCase>) => {
    setDraft({ ...draft, ...patch })
    setIssue(null)
  }
  const save = () => {
    const entries = cases.slice()
    entries[index] = draft
    const result = prepareJavaCases(entries, params)
    if ('issue' in result) setIssue(result.issue)
    else onSave(result)
  }
  return (
    <div className={styles.caseForm}>
      <label>
        {t('standalone.designerJava.caseName')}
        <Input
          value={draft.name}
          onChange={(event) => change({ name: event.target.value })}
          aria-invalid={issue === 'invalidName'}
          autoComplete="off"
          spellCheck={false}
        />
      </label>
      {params.length > 0 && (
        <label>
          {t('standalone.designerJava.caseInput')} · <code>{params.join(', ')}</code>
          <Input.TextArea
            aria-label={t('standalone.designerJava.caseInput')}
            value={draft.input}
            placeholder="{}"
            autoSize={{ minRows: 1, maxRows: 5 }}
            onChange={(event) => change({ input: event.target.value })}
            aria-invalid={issue === 'invalidInput'}
            autoComplete="off"
            spellCheck={false}
          />
        </label>
      )}
      <label>
        {t('standalone.designerJava.expected')} · <code>{returns.join(', ') || '{}'}</code>
        <Input.TextArea
          aria-label={t('standalone.designerJava.expected')}
          value={draft.expected}
          autoSize={{ minRows: 2, maxRows: 6 }}
          onChange={(event) => change({ expected: event.target.value })}
          aria-invalid={issue === 'invalidExpected'}
          autoComplete="off"
          spellCheck={false}
        />
      </label>
      <small>{t('standalone.designerJava.reviewOutput')}</small>
      {issue && <CaseError issue={issue} />}
      <Space wrap>
        <Button type="primary" onClick={save}>
          {index === cases.length
            ? t('standalone.designerJava.confirmAdd')
            : t('standalone.designerJava.confirmEdit')}
        </Button>
        <Button onClick={onCancel}>{t('common.cancel')}</Button>
      </Space>
    </div>
  )
}

function CasesImport({
  cases,
  params,
  onSave,
  label,
}: Pick<EditorProps, 'cases' | 'params' | 'onSave'> & { label: string }) {
  const picker = useRef<HTMLInputElement>(null)
  const request = useRef(0)
  const [loading, setLoading] = useState(false)
  const [issue, setIssue] = useState<CaseErrorCode | null>(null)
  // Editing, replacing the XML or leaving the dialog unmounts this picker.
  useLayoutEffect(
    () => () => {
      request.current++
    },
    []
  )
  const append = async (file: File) => {
    const id = ++request.current
    setIssue(null)
    setLoading(true)
    const next = await importJavaCases(file, cases, params)
    if (request.current !== id) return
    setLoading(false)
    if ('issue' in next) setIssue(next.issue)
    else onSave(next)
  }
  return (
    <>
      <input
        hidden
        type="file"
        ref={picker}
        accept=".json"
        aria-label={label}
        onChange={(event) => {
          const file = event.currentTarget.files?.[0]
          event.currentTarget.value = ''
          if (file) void append(file)
        }}
      />
      <Button
        loading={loading}
        icon={<UploadOutlined aria-hidden />}
        onClick={() => picker.current?.click()}
      >
        {label}
      </Button>
      {issue && <CaseError issue={issue} />}
    </>
  )
}

export function DesignerJavaCases({ xml, currentInput }: CasesProps) {
  const { params, returns } = xml.source
  const reviewing = !('filename' in xml)
  const { t } = useTranslation()
  const [suite, setSuite] = useState<JavaSuite | null>(null)
  const [editor, setEditor] = useState<{ index: number; initial: JavaCase } | null>(null)
  const cases = suite?.cases ?? []
  const remove = (index: number) => {
    const next = prepareJavaCases(
      cases.filter((_, i) => i !== index),
      params
    )
    setSuite('issue' in next ? null : next)
  }
  return (
    <section className={styles.casePanel}>
      <h3 aria-live="polite">
        {reviewing ? t('standalone.designerJava.review') : t('standalone.designerJava.cases')} ·{' '}
        {cases.length}
      </h3>
      <p>
        {reviewing
          ? t('standalone.designerJava.reviewHint')
          : t('standalone.designerJava.privateCases')}
      </p>
      {editor ? (
        <CaseEditor
          {...editor}
          cases={cases}
          params={params}
          returns={returns}
          onSave={(next) => {
            setSuite(next)
            setEditor(null)
          }}
          onCancel={() => setEditor(null)}
        />
      ) : (
        // XML downloads, deleting/appending cases and entering the editor invalidate
        // the current commands, results and pending file reads together.
        <DesignerJavaSuite
          key={(reviewing ? 'review' : xml.filename) + ':' + cases.length}
          xml={xml}
          suite={suite}
          onEdit={(index) => setEditor({ index, initial: cases[index] })}
          onRemove={remove}
        >
          {!reviewing &&
            (cases.length < maxJavaCases ? (
              <Button
                icon={<PlusOutlined aria-hidden />}
                disabled={currentInput === null}
                onClick={() =>
                  setEditor({
                    index: cases.length,
                    initial: { name: '', input: currentInput || '{}', expected: '' },
                  })
                }
              >
                {t('standalone.designerJava.useInput')}
              </Button>
            ) : (
              <p>{t('standalone.designerJava.caseCount')}</p>
            ))}
          {reviewing && suite ? (
            <Button onClick={() => setSuite(null)}>
              {t('standalone.designerJava.clearCases')}
            </Button>
          ) : (
            cases.length < maxJavaCases && (
              <CasesImport
                label={
                  reviewing
                    ? t('standalone.designerJava.chooseCases')
                    : t('standalone.designerJava.importCases')
                }
                cases={cases}
                params={params}
                onSave={setSuite}
              />
            )
          )}
        </DesignerJavaSuite>
      )}
    </section>
  )
}
