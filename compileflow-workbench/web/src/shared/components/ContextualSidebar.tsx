import {
  AppstoreOutlined,
  BookOutlined,
  BranchesOutlined,
  CloudServerOutlined,
  DatabaseOutlined,
  MenuFoldOutlined,
  MenuUnfoldOutlined,
  MonitorOutlined,
} from '@ant-design/icons'
import type { MenuProps } from 'antd'
import { Button, Drawer, Menu } from 'antd'
import type { TFunction } from 'i18next'
import { memo, useCallback, useEffect, useMemo, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, useLocation, useNavigate } from 'react-router-dom'

import { isStandaloneMode } from '@/shared/config/buildConfig'
import { LEARN_CATEGORIES } from '@/shared/constants'
import { useSidebar } from '@/shared/contexts/SidebarContext'
import { useExecutionCapabilities } from '@/shared/hooks/useExecutionCapabilities'
import { useMediaQuery } from '@/shared/hooks/useMediaQuery'
import {
  executionPath,
  hasProcessObservability,
  type ExecutionTarget,
} from '@/shared/navigation/executionNavigation'
import type { SidebarDomain } from '@/shared/navigation/hubRoots'
import { createLearnExamplesPath, isRouteWithin, ROUTES } from '@/shared/navigation/routes'

import styles from './ContextualSidebar.module.css'

type MenuItems = NonNullable<MenuProps['items']>
type MenuClickInfo = Parameters<NonNullable<MenuProps['onClick']>>[0]
const menuLink = (path: string, label: string) => <Link to={path}>{label}</Link>

const buildLearnMenuItems = (t: TFunction): MenuItems => [
  {
    key: 'examples',
    icon: <AppstoreOutlined />,
    label: t('sidebar.exampleCategories'),
    children: [
      {
        key: createLearnExamplesPath({ category: LEARN_CATEGORIES.BEGINNER }),
        label: menuLink(
          createLearnExamplesPath({ category: LEARN_CATEGORIES.BEGINNER }),
          t('sidebar.category.basics')
        ),
      },
      {
        key: createLearnExamplesPath({ category: LEARN_CATEGORIES.BUSINESS }),
        label: menuLink(
          createLearnExamplesPath({ category: LEARN_CATEGORIES.BUSINESS }),
          t('sidebar.category.business')
        ),
      },
      {
        key: createLearnExamplesPath({ category: LEARN_CATEGORIES.ADVANCED }),
        label: menuLink(
          createLearnExamplesPath({ category: LEARN_CATEGORIES.ADVANCED }),
          t('sidebar.category.advanced')
        ),
      },
    ],
  },
  {
    key: ROUTES.LEARN_EXAMPLES,
    icon: <BookOutlined />,
    label: menuLink(ROUTES.LEARN_EXAMPLES, t('sidebar.tutorials')),
  },
]

const buildOperateMenuItems = (t: TFunction, target?: ExecutionTarget): MenuItems => {
  const local = isStandaloneMode()
  const path = local ? ROUTES.OPERATE_EXECUTIONS : executionPath(target)
  return [
    {
      key: ROUTES.OPERATE,
      icon: <MonitorOutlined />,
      label: menuLink(ROUTES.OPERATE, t('studio.overview')),
    },
    ...(path
      ? [
          {
            key: path,
            icon: <CloudServerOutlined />,
            label: menuLink(path, t(local ? 'standalone.execution' : 'studio.execution')),
          },
        ]
      : []),
    ...(local
      ? [
          {
            key: ROUTES.OPERATE_DURABLE_RUNS,
            icon: <BranchesOutlined />,
            label: menuLink(ROUTES.OPERATE_DURABLE_RUNS, t('standalone.runs')),
          },
        ]
      : []),
    {
      key: ROUTES.OPERATE_PROCESSES,
      icon: <AppstoreOutlined />,
      label: menuLink(ROUTES.OPERATE_PROCESSES, t('nav.ops.processes')),
    },
    {
      key: ROUTES.OPERATE_DEPLOYMENTS,
      icon: <CloudServerOutlined />,
      label: menuLink(ROUTES.OPERATE_DEPLOYMENTS, t('nav.ops.deployment')),
    },
    ...(local || hasProcessObservability(target)
      ? [
          {
            key: ROUTES.OPERATE_MONITORING,
            icon: <MonitorOutlined />,
            label: menuLink(ROUTES.OPERATE_MONITORING, t('nav.ops.monitoring')),
          },
          {
            key: ROUTES.OPERATE_LOGS,
            icon: <DatabaseOutlined />,
            label: menuLink(ROUTES.OPERATE_LOGS, t('nav.ops.logs')),
          },
        ]
      : []),
  ]
}

const buildMenuItems = (
  domain: SidebarDomain,
  t: TFunction,
  target?: ExecutionTarget
): MenuItems => {
  if (domain === 'learn') return buildLearnMenuItems(t)
  return buildOperateMenuItems(t, target)
}

const getSelectedKey = (domain: SidebarDomain, pathname: string, search: string): string => {
  if (domain === 'learn') {
    const requestedCategory = new URLSearchParams(search).get('category')
    const category = Object.values(LEARN_CATEGORIES).find(
      (candidate) => candidate === requestedCategory
    )
    return category ? createLearnExamplesPath({ category }) : ROUTES.LEARN_EXAMPLES
  }

  if (
    isRouteWithin(pathname, ROUTES.OPERATE_DEPLOYMENTS) ||
    pathname === ROUTES.OPERATE_DEPLOY_WIZARD
  ) {
    return ROUTES.OPERATE_DEPLOYMENTS
  }
  if (pathname === ROUTES.OPERATE) return ROUTES.OPERATE
  if (isRouteWithin(pathname, ROUTES.OPERATE_EXECUTIONS)) return ROUTES.OPERATE_EXECUTIONS
  if (isRouteWithin(pathname, ROUTES.OPERATE_PROCESSES)) return ROUTES.OPERATE_PROCESSES
  if (isRouteWithin(pathname, ROUTES.OPERATE_MONITORING)) return ROUTES.OPERATE_MONITORING
  if (isRouteWithin(pathname, ROUTES.OPERATE_DURABLE_RUNS)) return ROUTES.OPERATE_DURABLE_RUNS
  if (isRouteWithin(pathname, ROUTES.OPERATE_LOGS)) return ROUTES.OPERATE_LOGS
  return ''
}

function ContextualSidebarComponent({ domain }: { domain: SidebarDomain }) {
  const location = useLocation()
  const navigate = useNavigate()
  const { t } = useTranslation()
  const { isCollapsed, sidebarWidth, toggleCollapse } = useSidebar()
  const isMobile = useMediaQuery('(max-width: 767px)')
  const [isMobileOpen, setIsMobileOpen] = useState(false)

  useEffect(() => {
    setIsMobileOpen(false)
  }, [isMobile, location.pathname, location.search])

  const { capabilities } = useExecutionCapabilities()
  const target = capabilities?.target
  const menuItems = useMemo(() => buildMenuItems(domain, t, target), [domain, t, target])

  const handleMenuClick = useCallback(
    ({ key, domEvent }: MenuClickInfo) => {
      setIsMobileOpen(false)
      if (!(domEvent.target as HTMLElement).closest('a') && key.startsWith('/')) {
        void navigate(key)
      }
    },
    [navigate]
  )

  const menu = (
    <Menu
      mode="inline"
      selectedKeys={[getSelectedKey(domain, location.pathname, location.search)]}
      items={menuItems}
      inlineCollapsed={!isMobile && isCollapsed}
      className={styles.menu}
      onClick={handleMenuClick}
    />
  )

  if (isMobile) {
    return (
      <>
        <Button
          type="default"
          size="small"
          icon={<MenuUnfoldOutlined />}
          onClick={() => setIsMobileOpen(true)}
          aria-label={t('navigation.openSidebar')}
          aria-expanded={isMobileOpen}
          aria-haspopup="dialog"
          data-domain={domain}
          className={styles.mobileOpenButton}
        />
        <Drawer
          title={t(domain === 'learn' ? 'nav.learn' : 'nav.ops')}
          placement="left"
          open={isMobileOpen}
          onClose={() => setIsMobileOpen(false)}
          size="min(280px, 84vw)"
          closable={{ 'aria-label': t('navigation.closeSidebar') }}
          styles={{ body: { padding: 0 } }}
          className={styles.mobileDrawer}
        >
          <div data-domain={domain}>{menu}</div>
        </Drawer>
      </>
    )
  }

  return (
    <div className={styles.sidebar} data-domain={domain} style={{ width: sidebarWidth }}>
      <div className={styles.toolbar}>
        <Button
          type="text"
          size="small"
          icon={isCollapsed ? <MenuUnfoldOutlined /> : <MenuFoldOutlined />}
          onClick={toggleCollapse}
          aria-label={t(isCollapsed ? 'navigation.expandSidebar' : 'navigation.collapseSidebar')}
          className={styles.collapseBtn}
        />
      </div>
      {menu}
    </div>
  )
}

export default memo(ContextualSidebarComponent)
