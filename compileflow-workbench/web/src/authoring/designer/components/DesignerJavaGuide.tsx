import { DownloadOutlined } from '@ant-design/icons'
import type { Graph } from '@antv/x6'
import { Alert, Button, Input, Space, Tag, Typography } from 'antd'
import { useMemo, useState } from 'react'
import { flushSync } from 'react-dom'
import { useTranslation } from 'react-i18next'

import { useAppDispatch } from '@/app/hooks'
import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'

import { revealGraphCell } from '../canvas/graphViewport'
import { openRightPanelTab, selectNode, switchView } from '../store/uiSlice'

import { DesignerJavaCases } from './DesignerJavaCases'
import {
  diagnosticNode,
  type DownloadedJavaSource,
  downloadJavaSource,
  type JavaCaseSource,
  prepareJavaSource,
  runWithInput,
} from './designerJavaExport'
import styles from './DesignerJavaGuide.module.css'
import { JavaCommand } from './JavaCommand'

interface GuideProps {
  flow: UnifiedProcessDefinition
  graph: Graph | null
  onClose: () => void
  onValidate: () => void
}

function RunCommand({ xml }: { xml: JavaCaseSource }) {
  const { params } = xml.source
  const download = 'filename' in xml ? xml : null
  const { t } = useTranslation()
  const [input, setInput] = useState('')
  const run = download && runWithInput(download.run, input, params)
  return (
    <>
      {download && (
        <section>
          <h3>{t('standalone.javaRun')}</h3>
          <p>{t('standalone.designerJava.runHint')}</p>
          {params.length > 0 && (
            <div className={styles.input}>
              <label>
                {t('standalone.designerJava.inputs')} · <code>{params.join(', ')}</code>
                <Input.TextArea
                  aria-label={t('standalone.designerJava.inputs')}
                  placeholder="{}"
                  autoSize={{ minRows: 1, maxRows: 5 }}
                  value={input}
                  status={run ? undefined : 'error'}
                  aria-invalid={!run}
                  spellCheck={false}
                  autoComplete="off"
                  onChange={(event) => setInput(event.target.value)}
                />
              </label>
              <Typography.Text type="secondary">
                {t('standalone.designerJava.history')}
              </Typography.Text>
            </div>
          )}
          {run ? (
            <JavaCommand command={run} label={t('standalone.copyRun')} />
          ) : (
            <Alert type="error" showIcon title={t('standalone.designerJava.invalidInput')} />
          )}
        </section>
      )}
      <DesignerJavaCases xml={xml} currentInput={run ? input : null} />
    </>
  )
}

function DiagnosticLocator({ flow, graph, onClose }: Omit<GuideProps, 'onValidate'>) {
  const { t } = useTranslation()
  const dispatch = useAppDispatch()
  const [text, setText] = useState('')
  const id = diagnosticNode(text, flow)
  const cell = id && graph?.getCellById(id)
  const canLocate = cell && cell.isNode()
  const locate = () => {
    if (!graph || !cell || !canLocate || !id) return
    // The graph stays mounted in XML mode but must be visible before centering a cell.
    flushSync(() => {
      dispatch(switchView('visual'))
      dispatch(selectNode(id))
      dispatch(openRightPanelTab({ tab: 'properties', collapseLeft: false }))
      onClose()
    })
    revealGraphCell(graph, cell)
  }
  return (
    <details>
      <summary>{t('standalone.designerJava.diagnostic')}</summary>
      <p>{t('standalone.designerJava.diagnosticHint')}</p>
      <Space.Compact block>
        <Input
          aria-label={t('standalone.designerJava.diagnostic')}
          value={text}
          onChange={(event) => setText(event.target.value)}
          onPressEnter={locate}
          placeholder="node=..."
          autoComplete="off"
          spellCheck={false}
        />
        <Button disabled={!canLocate} onClick={locate}>
          {t('designer.publicationDiagnostic.locate')}
        </Button>
      </Space.Compact>
      {text && !canLocate && (
        <Typography.Text type="danger" role="alert">
          {t('standalone.designerJava.missingNode')}
        </Typography.Text>
      )}
    </details>
  )
}

export default function DesignerJavaGuide({ flow, graph, onClose, onValidate }: GuideProps) {
  const { t } = useTranslation()
  const source = useMemo(() => prepareJavaSource(flow), [flow])
  const [download, setDownload] = useState<DownloadedJavaSource | null>(null)
  const [failed, setFailed] = useState(false)
  const [review, setReview] = useState(false)
  if ('issue' in source) {
    const message = {
      invalidCode: t('standalone.designerJava.invalidCode'),
      invalidProcess: t('standalone.designerJava.invalidProcess'),
      invalidXml: t('standalone.designerJava.invalidXml'),
      tooLarge: t('standalone.designerJava.tooLarge'),
    }[source.issue]
    return (
      <div className={styles.guide}>
        <Alert type="warning" showIcon title={message} />
        {source.issue === 'invalidProcess' && (
          <Button
            onClick={() => {
              onClose()
              onValidate()
            }}
          >
            {t('standalone.designerJava.validate')}
          </Button>
        )}
      </div>
    )
  }
  const downloadXml = () => {
    try {
      setDownload({ ...downloadJavaSource(source), source })
      setFailed(false)
    } catch {
      setDownload(null)
      setFailed(true)
    }
  }
  return (
    <div className={styles.guide}>
      <section className={styles.source}>
        <div className={styles.identity}>
          <Tag color="blue">{flow.type}</Tag>
          <strong>{flow.code}</strong>
          <Tag color={source.warnings ? 'orange' : 'green'}>
            {source.warnings
              ? t('standalone.designerJava.warnings', { total: source.warnings })
              : t('standalone.designerJava.valid')}
          </Tag>
        </div>
        <p>{t('standalone.designerJava.browser')}</p>
        <Space wrap>
          <Button
            type={download ? 'default' : 'primary'}
            icon={<DownloadOutlined aria-hidden />}
            onClick={downloadXml}
          >
            {t('standalone.designerJava.download')}
          </Button>
          {!download && !review && (
            <Button onClick={() => setReview(true)}>{t('standalone.designerJava.review')}</Button>
          )}
        </Space>
        {failed && (
          <Alert showIcon type="error" title={t('standalone.designerJava.downloadFailed')} />
        )}
        {download && (
          <p role="status">
            <code>{download.filename}</code> · {t('standalone.designerJava.path')}
          </p>
        )}
      </section>
      <div>
        {t('standalone.javaSetup')}{' '}
        <Typography.Link
          href="https://github.com/alibaba/compileflow"
          target="_blank"
          rel="noopener noreferrer"
        >
          {t('standalone.javaSource')}
        </Typography.Link>
      </div>
      {download && (
        <section>
          <h3>{t('standalone.javaCheck')}</h3>
          <p>{t('standalone.javaTrust')}</p>
          <JavaCommand command={download.check} label={t('standalone.copyCheck')} />
        </section>
      )}
      {(download || review) && <RunCommand xml={download ?? { source }} />}
      {download && <DiagnosticLocator flow={flow} graph={graph} onClose={onClose} />}
    </div>
  )
}
