import { Button, Result, Space } from 'antd'
import { useTranslation } from 'react-i18next'
import { Link } from 'react-router-dom'

import { ROUTES } from '@/shared/navigation/routes'

export default function ServerRequiredPage() {
  const { t } = useTranslation()
  return (
    <Result
      status="info"
      title={t('standalone.serverRequired')}
      subTitle={t('standalone.serverDescription')}
      extra={
        <Space wrap>
          <Link to={ROUTES.BUILD}>
            <Button type="primary">{t('standalone.backToBuild')}</Button>
          </Link>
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
