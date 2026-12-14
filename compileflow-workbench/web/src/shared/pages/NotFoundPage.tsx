import { HomeOutlined } from '@ant-design/icons'
import { Button, Result } from 'antd'
import { useTranslation } from 'react-i18next'
import { useNavigate } from 'react-router-dom'

import { isSiteWorkbench } from '@/shared/config/siteEntry'
import { usePageTitle } from '@/shared/hooks/usePageTitle'
import { ROUTES } from '@/shared/navigation/routes'

const NotFoundPage: React.FC = () => {
  usePageTitle('pageTitle.notFound')
  const navigate = useNavigate()
  const site = isSiteWorkbench()
  const { t } = useTranslation()

  return (
    <div
      style={{
        flex: 1,
        minHeight: 0,
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'center',
        background: 'var(--bg-secondary)',
      }}
    >
      <Result
        status="404"
        title={<h1 style={{ margin: 0, fontSize: 'inherit' }}>404</h1>}
        subTitle={t('notFound.message')}
        extra={
          <Button
            type="primary"
            icon={<HomeOutlined />}
            onClick={() => navigate(site ? ROUTES.BUILD : ROUTES.HOME)}
          >
            {t(site ? 'navigation.workspace' : 'notFound.home')}
          </Button>
        }
      />
    </div>
  )
}

export default NotFoundPage
