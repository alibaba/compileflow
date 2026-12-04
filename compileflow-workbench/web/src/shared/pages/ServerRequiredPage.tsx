import { Button, Result, Space } from 'antd'
import { useTranslation } from 'react-i18next'
import { useNavigate } from 'react-router-dom'

import { usePageTitle } from '@/shared/hooks/usePageTitle'
import { ROUTES } from '@/shared/navigation/routes'

export default function ServerRequiredPage() {
  const { t } = useTranslation()
  const navigate = useNavigate()
  usePageTitle('standalone.serverRequired')
  return (
    <Result
      status="info"
      title={t('standalone.serverRequired')}
      subTitle={t('standalone.serverDescription')}
      extra={
        <Space wrap>
          <Button type="primary" onClick={() => navigate(ROUTES.BUILD)}>
            {t('standalone.backToBuild')}
          </Button>
          <Button
            href="https://github.com/alibaba/compileflow/blob/master/compileflow-workbench/DEPLOYMENT.md"
            target="_blank"
            rel="noopener noreferrer"
          >
            {t('standalone.deploy')}
          </Button>
        </Space>
      }
    />
  )
}
