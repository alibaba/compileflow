import { BookOutlined, BranchesOutlined, DashboardOutlined, HomeOutlined } from '@ant-design/icons'
import type { MenuProps } from 'antd'
import { Menu } from 'antd'
import { useTranslation } from 'react-i18next'
import { Link, useLocation } from 'react-router-dom'

import { isStandaloneMode } from '@/shared/config/buildConfig'
import { useTheme } from '@/shared/contexts/ThemeContext'
import { isHubRootPath } from '@/shared/navigation/hubRoots'
import { isRouteWithin, MODULE_META, ROUTES } from '@/shared/navigation/routes'

import styles from './NavMenu.module.css'

interface NavMenuProps {
  mode?: 'horizontal' | 'vertical'
  onNavigate?: () => void
}

export function NavMenu({ mode = 'horizontal', onNavigate }: NavMenuProps) {
  const location = useLocation()
  const { t } = useTranslation()
  const { theme } = useTheme()
  const isHub = isHubRootPath(location.pathname)
  const menuItems: MenuProps['items'] = [
    {
      key: ROUTES.HOME,
      label: (
        <Link className={styles.navLink} to={ROUTES.HOME}>
          <HomeOutlined aria-hidden="true" />
          {t('nav.home')}
        </Link>
      ),
    },
    {
      key: ROUTES.LEARN,
      label: (
        <Link className={styles.navLink} to={ROUTES.LEARN}>
          <BookOutlined aria-hidden="true" />
          {t(MODULE_META.learn.labelKey)}
        </Link>
      ),
    },
    {
      key: ROUTES.BUILD,
      label: (
        <Link className={styles.navLink} to={ROUTES.BUILD}>
          <BranchesOutlined aria-hidden="true" />
          {t(MODULE_META.build.labelKey)}
        </Link>
      ),
    },
    {
      key: ROUTES.OPERATE,
      label: (
        <Link className={styles.navLink} to={ROUTES.OPERATE}>
          <DashboardOutlined aria-hidden="true" />
          {t(MODULE_META.operate.labelKey)}
        </Link>
      ),
    },
  ]

  const getActiveKey = () => {
    if (location.pathname === ROUTES.HOME) return ROUTES.HOME
    return [ROUTES.LEARN, ROUTES.BUILD, ROUTES.OPERATE].find((root) =>
      isRouteWithin(location.pathname, root)
    )
  }

  const modeClass = mode === 'horizontal' ? styles.navMenuHorizontal : styles.navMenuVertical
  const activeKey = getActiveKey()

  return (
    <Menu
      role="navigation"
      aria-label={t('navigation.mainMenu')}
      theme={theme === 'dark' ? 'dark' : 'light'}
      mode={mode}
      selectedKeys={activeKey ? [activeKey] : []}
      items={
        isStandaloneMode() ? menuItems.filter((item) => item?.key !== ROUTES.OPERATE) : menuItems
      }
      onClick={onNavigate}
      className={`navMenu ${styles.navMenu} ${modeClass} ${isHub ? styles.navMenuHub : ''}`}
    />
  )
}
