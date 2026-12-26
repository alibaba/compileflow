import { BookOutlined, BranchesOutlined, DashboardOutlined, HomeOutlined } from '@ant-design/icons'
import type { MenuProps, MenuRef } from 'antd'
import { Menu } from 'antd'
import { useLayoutEffect, useRef } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, useLocation } from 'react-router-dom'

import { isSiteWorkbench } from '@/shared/config/siteEntry'
import { useTheme } from '@/shared/contexts/ThemeContext'
import { isHubRootPath } from '@/shared/navigation/hubRoots'
import { isRouteWithin, matchesRoute, MODULE_META, ROUTES } from '@/shared/navigation/routes'

import styles from './NavMenu.module.css'

interface NavMenuProps {
  mode?: 'horizontal' | 'vertical'
  onNavigate?: () => void
}

export function NavMenu({ mode = 'horizontal', onNavigate }: NavMenuProps) {
  const menuRef = useRef<MenuRef>(null)
  useLayoutEffect(() => {
    // Commit the menu layout before its nested ResizeObservers subscribe.
    // WebKit can otherwise deliver stale zero-sized entries on the initial render.
    if (mode === 'horizontal') menuRef.current?.menu?.list.getBoundingClientRect()
  }, [mode])

  const location = useLocation()
  const { t } = useTranslation()
  const { theme } = useTheme()
  const isHub = isHubRootPath(location.pathname)
  const menuItems: MenuProps['items'] = [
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

  if (!isSiteWorkbench()) {
    menuItems.unshift({
      key: ROUTES.HOME,
      label: (
        <Link className={styles.navLink} to={ROUTES.HOME}>
          <HomeOutlined aria-hidden="true" />
          {t('nav.home')}
        </Link>
      ),
    })
  }

  const getActiveKey = () => {
    if (matchesRoute(location.pathname, ROUTES.HOME)) return ROUTES.HOME
    return [ROUTES.LEARN, ROUTES.BUILD, ROUTES.OPERATE].find((root) =>
      isRouteWithin(location.pathname, root)
    )
  }

  const modeClass = mode === 'horizontal' ? styles.navMenuHorizontal : styles.navMenuVertical
  const activeKey = getActiveKey()

  return (
    <Menu
      ref={menuRef}
      role="navigation"
      aria-label={t('navigation.mainMenu')}
      theme={theme === 'dark' ? 'dark' : 'light'}
      mode={mode}
      selectedKeys={activeKey ? [activeKey] : []}
      items={menuItems}
      onClick={onNavigate}
      className={`navMenu ${styles.navMenu} ${modeClass} ${isHub ? styles.navMenuHub : ''}`}
    />
  )
}
