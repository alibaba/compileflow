import { CheckCircleOutlined, PlayCircleOutlined, RocketOutlined } from '@ant-design/icons'
import { Alert, Button, Flex, Modal, Select, Typography } from 'antd'
import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useNavigate } from 'react-router-dom'

import { getMockPublishedProcess, listMockProcessVersions } from '@/shared/api/mockProcessData'
import type { ProcessSummary } from '@/shared/contracts'
import { formatDateTime } from '@/shared/i18n/dateTime'
import {
  createOperateDeployWizardPath,
  createOperateExecutionPath,
} from '@/shared/navigation/routes'
import { FlowPreview } from '@/shared/processes/presentation/FlowPreview'

export function latestPublicationVersion(code: string) {
  return listMockProcessVersions(code, { limit: 1 }).data[0]?.version
}

export function PublicationHistory({
  process,
  loading,
  onPublish,
  onClose,
}: {
  process: ProcessSummary
  loading: boolean
  onPublish: (code: string, revision: string) => Promise<void>
  onClose: () => void
}) {
  const { t } = useTranslation()
  const navigate = useNavigate()
  const { code: processCode } = process
  const [selection, setSelection] = useState<string>()
  const versions = listMockProcessVersions(processCode).data
  const release = versions.find((item) => item.version === selection) ?? versions[0]
  const snapshot = release && getMockPublishedProcess(processCode, release.version)
  const target = { processCode, version: release?.version }
  return (
    <Modal
      open
      width={700}
      onCancel={onClose}
      title={
        <span style={{ overflowWrap: 'anywhere' }}>
          {t('process.history') + ' · ' + processCode}
        </span>
      }
      footer={
        <Flex gap="small" wrap justify="end">
          <Button
            type={release ? 'default' : 'primary'}
            icon={<CheckCircleOutlined aria-hidden="true" />}
            loading={loading}
            onClick={() => void onPublish(processCode, process.revision)}
          >
            {t('process.publishDraft')}
          </Button>
          {release && (
            <>
              <Button
                icon={<PlayCircleOutlined aria-hidden="true" />}
                onClick={() => navigate(createOperateExecutionPath(target))}
              >
                {t('executions.submit')}
              </Button>
              <Button
                type="primary"
                icon={<RocketOutlined aria-hidden="true" />}
                onClick={() => navigate(createOperateDeployWizardPath(target))}
              >
                {t('deployment.deploy')}
              </Button>
            </>
          )}
        </Flex>
      }
    >
      {snapshot ? (
        <Flex vertical gap="middle">
          <Select
            aria-label={t('deployment.version')}
            value={release.version}
            onChange={setSelection}
            options={versions.map((version) => ({
              value: version.version,
              label: [version.version, formatDateTime(version.createdAt), version.publishedBy].join(
                ' · '
              ),
            }))}
          />
          <Typography.Text strong>
            {snapshot.name} · {snapshot.type}
          </Typography.Text>
          <FlowPreview xml={snapshot.xml} modelType={snapshot.type} />
          <details>
            <summary style={{ cursor: 'pointer' }}>{t('process.snapshot')} · XML</summary>
            <pre style={{ maxHeight: '28vh', overflow: 'auto' }}>{snapshot.xml}</pre>
          </details>
        </Flex>
      ) : (
        <Alert type="info" showIcon title={t('process.publishFirst')} />
      )}
    </Modal>
  )
}
