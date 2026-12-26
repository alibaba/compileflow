import { HomeOutlined } from '@ant-design/icons'
import { Breadcrumb as AntBreadcrumb } from 'antd'
import { memo } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, useLocation } from 'react-router-dom'

import { isSiteWorkbench } from '@/shared/config/siteEntry'
import { getBreadcrumbsForPath } from '@/shared/navigation/breadcrumbs'
import { ROUTES } from '@/shared/navigation/routes'

import styles from './Breadcrumb.module.css'

function BreadcrumbComponent() {
  const { t } = useTranslation()
  const { pathname } = useLocation()
  const breadcrumbs = getBreadcrumbsForPath(pathname)

  if (breadcrumbs.length === 0) {
    return null
  }

  const items = breadcrumbs.map((crumb, index) => ({
    title:
      index < breadcrumbs.length - 1 ? (
        <Link to={crumb.path}>{t(crumb.labelKey)}</Link>
      ) : (
        t(crumb.labelKey)
      ),
  }))
  if (!isSiteWorkbench()) {
    items.unshift({
      title: (
        <Link to={ROUTES.HOME} aria-label={t('nav.home')}>
          <HomeOutlined />
        </Link>
      ),
    })
  }

  return (
    <AntBreadcrumb
      className={styles.breadcrumb}
      items={items}
      aria-label={t('common.breadcrumb')}
    />
  )
}

export default memo(BreadcrumbComponent)
