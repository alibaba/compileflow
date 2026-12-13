import { Alert, Button, Form, Input, Modal, Radio, Spin } from 'antd'
import { useCallback, useEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'

import { listPublishedProcesses, listProcessVersions } from '@/shared/api/processes'
import { isStandaloneMode } from '@/shared/config/buildConfig'
import { formatDateTime } from '@/shared/i18n/dateTime'

import styles from './ExecutionRouteFields.module.css'

type PickerKind = 'process' | 'version' | 'alias'
type Choice = { value: string; description?: string }
type ChoicePage = { choices: Choice[]; cursor: string | null }

const PAGE_SIZE = 30

async function readChoices(
  kind: PickerKind,
  code: string,
  prefix: string,
  cursor?: string
): Promise<ChoicePage> {
  if (kind === 'process') {
    const page = await listPublishedProcesses({
      limit: PAGE_SIZE,
      codePrefix: prefix || undefined,
      cursor,
    })
    return { choices: page.codes.map((value) => ({ value })), cursor: page.nextCursor }
  }
  if (kind === 'alias') {
    const { listMockDeploymentRoutes } = await import('@/shared/api/mockProcessData')
    const choices = listMockDeploymentRoutes()
      .filter((route) => route.processCode === code && route.alias.startsWith(prefix))
      .map((route) => ({
        value: route.alias,
        description: [
          route.stableVersion,
          route.candidateVersion &&
            route.candidateVersion + ' (' + (route.candidateWeightBps ?? 0) / 100 + '%)',
        ]
          .filter(Boolean)
          .join(' · '),
      }))
    return { choices, cursor: null }
  }
  const page = await listProcessVersions(code, {
    limit: PAGE_SIZE,
    versionPrefix: prefix || undefined,
    cursor,
  })
  return {
    choices: page.data.map((version) => ({
      value: version.version,
      description: [formatDateTime(version.createdAt), version.changelog]
        .filter(Boolean)
        .join(' · '),
    })),
    cursor: page.nextCursor,
  }
}

function useChoicePage(kind: PickerKind, code: string, prefix: string) {
  const [page, setPage] = useState<ChoicePage>({ choices: [], cursor: null })
  const [loading, setLoading] = useState(true)
  const [failedRequest, setFailedRequest] = useState<{ cursor?: string } | null>(null)
  const generation = useRef(0)
  const load = useCallback(
    async (cursor?: string) => {
      const current = ++generation.current
      setLoading(true)
      setFailedRequest(null)
      try {
        const next = await readChoices(kind, code, prefix, cursor)
        if (current !== generation.current) return
        setPage((previous) => ({
          choices: Array.from(
            new Map(
              [...(cursor ? previous.choices : []), ...next.choices].map((choice) => [
                choice.value,
                choice,
              ])
            ).values()
          ),
          cursor: next.cursor,
        }))
      } catch {
        if (current === generation.current) setFailedRequest({ cursor })
      } finally {
        if (current === generation.current) setLoading(false)
      }
    },
    [kind, code, prefix]
  )
  useEffect(() => {
    void load()
    return () => {
      generation.current += 1
    }
  }, [load])
  return { page, loading, failedRequest, load }
}

function PickerResults({
  kind,
  code,
  prefix,
  onChoose,
}: {
  kind: PickerKind
  code: string
  prefix: string
  onChoose: (value: string) => void
}) {
  const { t } = useTranslation()
  const { page, loading, failedRequest, load } = useChoicePage(kind, code, prefix)
  return (
    <div className={styles.results}>
      {failedRequest && (
        <Alert
          type="warning"
          title={t('executions.catalogUnavailable')}
          action={
            <Button size="small" onClick={() => void load(failedRequest.cursor)}>
              {t('common.retry')}
            </Button>
          }
        />
      )}
      {loading && (
        <div role="status" className={styles.notice}>
          <Spin size="small" /> {t('common.loading')}
        </div>
      )}
      {!loading && !failedRequest && page.choices.length === 0 && (
        <p className={styles.notice}>{t('executions.catalogEmpty')}</p>
      )}
      <ul className={styles.choices}>
        {page.choices.map((choice) => (
          <li key={choice.value}>
            <button
              type="button"
              className={styles.choice}
              aria-label={choice.value}
              onClick={() => onChoose(choice.value)}
            >
              <strong>{choice.value}</strong>
              {choice.description && <span>{choice.description}</span>}
            </button>
          </li>
        ))}
      </ul>
      {page.cursor && !failedRequest && (
        <Button block disabled={loading} onClick={() => void load(page.cursor!)}>
          {t('executions.moreChoices')}
        </Button>
      )}
    </div>
  )
}

function PublishedPicker({
  kind,
  code,
  onChoose,
  onClose,
}: {
  kind: PickerKind
  code: string
  onChoose: (value: string) => void
  onClose: () => void
}) {
  const { t } = useTranslation()
  const [prefix, setPrefix] = useState('')
  return (
    <Modal
      open
      footer={null}
      onCancel={onClose}
      title={t(
        kind === 'alias'
          ? 'logs.routeAlias'
          : kind === 'process'
            ? 'executions.chooseProcess'
            : 'executions.chooseVersion'
      )}
      width={580}
    >
      <p className={styles.hint}>{kind !== 'process' ? code : t('executions.publishedOnly')}</p>
      <Input.Search
        aria-label={t('executions.catalogSearch')}
        placeholder={t('executions.catalogSearch')}
        allowClear
        onSearch={(value) => setPrefix(value.trim())}
      />
      <PickerResults
        key={JSON.stringify([kind, code, prefix])}
        kind={kind}
        code={code}
        prefix={prefix}
        onChoose={onChoose}
      />
    </Modal>
  )
}

/** Both execution engines share the same explicit routing inputs. Browse reads never admit work. */
export function ExecutionRouteFields() {
  const { t } = useTranslation()
  const form = Form.useFormInstance()
  const code = Form.useWatch('processCode', form) as string | undefined
  const selector = Form.useWatch('selector', form) as 'version' | 'alias' | undefined
  const [picker, setPicker] = useState<PickerKind | null>(null)
  const close = () => setPicker(null)
  const clearTarget = () => form.setFieldValue('target', '')
  const choose = (value: string) => {
    if (picker === 'process') {
      if (value !== form.getFieldValue('processCode')) {
        form.setFieldsValue({ processCode: value, target: '' })
      }
    } else {
      form.setFieldValue('target', value)
    }
    close()
  }
  return (
    <>
      <Form.Item
        name="processCode"
        label={t('durable.code')}
        rules={[{ required: true, whitespace: true }]}
      >
        <Input
          onChange={clearTarget}
          suffix={
            <Button
              type="link"
              size="small"
              aria-label={t('executions.chooseProcess')}
              onClick={() => setPicker('process')}
            >
              {t('executions.browse')}
            </Button>
          }
        />
      </Form.Item>
      <Form.Item name="selector" label={t('durable.selector')} rules={[{ required: true }]}>
        <Radio.Group onChange={clearTarget}>
          <Radio value="version">{t('durable.version')}</Radio>
          <Radio value="alias">Alias</Radio>
        </Radio.Group>
      </Form.Item>
      <Form.Item
        name="target"
        label={t('durable.target')}
        rules={[{ required: true, whitespace: true }]}
      >
        <Input
          suffix={
            selector !== 'alias' || isStandaloneMode() ? (
              <Button
                type="link"
                size="small"
                aria-label={t(
                  selector === 'alias' ? 'logs.routeAlias' : 'executions.chooseVersion'
                )}
                disabled={!code?.trim()}
                onClick={() => setPicker(selector === 'alias' ? 'alias' : 'version')}
              >
                {t('executions.browse')}
              </Button>
            ) : (
              // Keep the affix wrapper mounted when switching selectors; removing it
              // replaces the input DOM node and can lose focus or an in-flight edit.
              <span aria-hidden="true" />
            )
          }
        />
      </Form.Item>
      {picker && (
        <PublishedPicker
          kind={picker}
          code={code?.trim() ?? ''}
          onChoose={choose}
          onClose={close}
        />
      )}
    </>
  )
}

/** The two execution hosts share the same route and parameter editing surface. */
export function ExecutionInputFields({
  parameterName,
  rows = 6,
}: {
  parameterName: 'params' | 'paramsJson'
  rows?: number
}) {
  const { t } = useTranslation()
  return (
    <div className={styles.executionInputs}>
      <div className={styles.routeInputs}>
        <ExecutionRouteFields />
      </div>
      <Form.Item name={parameterName} label={t('durable.params')} className={styles.parameters}>
        <Input.TextArea rows={rows} spellCheck={false} />
      </Form.Item>
    </div>
  )
}
