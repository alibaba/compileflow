import { InfoCircleOutlined } from '@ant-design/icons'
import { useTranslation } from 'react-i18next'

import { APP_BUILD_CONFIG } from '../config/buildConfig'

import styles from './MockBanner.module.css'

interface MockBannerProps {
  style?: React.CSSProperties
  closable?: boolean
  onClose?: () => void
}

function MockBanner({ style, closable = false, onClose }: MockBannerProps) {
  const { t } = useTranslation()
  if (APP_BUILD_CONFIG.operateMode !== 'mock') {
    return null
  }

  return (
    <div className={styles.banner} style={style}>
      <InfoCircleOutlined className={styles.icon} aria-hidden />
      <div className={styles.text}>
        <span role="status">{t('mockBanner.message')}</span>
        <details className={styles.connection}>
          <summary>{t('mockBanner.connection')}</summary>
          <p>
            {t('mockBanner.prefix')} <code>VITE_COMPILEFLOW_OPERATE_MODE=real</code>{' '}
            {t('mockBanner.suffix')}
          </p>
        </details>
      </div>
      {closable && (
        <button
          type="button"
          className={styles.dismiss}
          onClick={onClose}
          aria-label={t('mockBanner.dismiss')}
        >
          ×
        </button>
      )}
    </div>
  )
}

export default MockBanner
