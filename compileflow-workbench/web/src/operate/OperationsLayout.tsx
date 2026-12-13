import { ExperimentOutlined, UndoOutlined } from '@ant-design/icons'
import { Button, Popconfirm } from 'antd'
import { useTranslation } from 'react-i18next'
import { Outlet } from 'react-router-dom'

import { isStandaloneMode } from '@/shared/config/buildConfig'
import { ROUTES } from '@/shared/navigation/routes'

import styles from './OperationsLayout.module.css'

function SandboxNotice() {
  const { t } = useTranslation()
  function reset() {
    // A reload replaces the in-memory simulator, including any pending async operations.
    // Leave browser storage (workspace drafts and user preferences) untouched.
    window.history.replaceState(window.history.state, '', '#' + ROUTES.OPERATE)
    window.location.reload()
  }
  return (
    <aside className={styles.notice} aria-label={t('standalone.sandbox')}>
      <strong>
        <ExperimentOutlined />
        {t('standalone.sandbox')}
      </strong>
      <span>{t('standalone.sandboxDetail')}</span>
      <Popconfirm
        title={t('standalone.resetConfirm')}
        description={t('standalone.resetDetail')}
        okText={t('standalone.reset')}
        cancelText={t('common.cancel')}
        onConfirm={reset}
        placement="bottomRight"
        styles={{ container: { maxWidth: 'min(320px, 86vw)' } }}
      >
        <Button type="text" size="small" icon={<UndoOutlined />}>
          {t('standalone.reset')}
        </Button>
      </Popconfirm>
    </aside>
  )
}

export default function OperationsLayout() {
  return (
    <div className={styles.surface} data-operations="">
      {isStandaloneMode() && <SandboxNotice />}
      <Outlet />
    </div>
  )
}
