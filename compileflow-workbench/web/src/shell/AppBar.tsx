import { ExportOutlined, GithubOutlined, GlobalOutlined, MenuOutlined } from '@ant-design/icons'
import { Button, Drawer, Layout } from 'antd'
import { useEffect, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, useLocation } from 'react-router-dom'

import ThemeToggle from '@/shared/components/ThemeToggle'
import { isStandaloneMode } from '@/shared/config/buildConfig'
import { isSiteWorkbench } from '@/shared/config/siteEntry'
import { useLanguage } from '@/shared/contexts/LanguageContext'
import type { Example } from '@/shared/contracts'
import { useExecutionCapabilities } from '@/shared/hooks/useExecutionCapabilities'
import { useMediaQuery } from '@/shared/hooks/useMediaQuery'
import { isHubRootPath } from '@/shared/navigation/hubRoots'
import { matchesRoute, ROUTES } from '@/shared/navigation/routes'
import Breadcrumb from '@/shell/components/Breadcrumb'

import styles from './AppBar.module.css'
import { AppMenu } from './components/AppMenu'
import { DeferredGlobalSearch, GlobalSearchTrigger } from './components/DeferredGlobalSearch'
import type { SearchableProcess } from './components/GlobalSearch'
import { NavMenu } from './components/NavMenu'
import brandMark from './mark.svg'

const { Header } = Layout

const NAVBAR_HEIGHT = 52
const BREADCRUMB_HEIGHT = 32
const GITHUB_URL = 'https://github.com/alibaba/compileflow'

export interface AppBarProps {
  loadExamples: () => Promise<Example[]>
  loadProcesses: () => Promise<SearchableProcess[]>
}

function useHeaderHeight(isMobile: boolean, hideBreadcrumb: boolean, isHub: boolean): void {
  useEffect(() => {
    const breadcrumbHeight = !isMobile && !hideBreadcrumb ? BREADCRUMB_HEIGHT : 0
    const totalHeight = !isMobile && isHub ? 64 : NAVBAR_HEIGHT + breadcrumbHeight
    document.documentElement.style.setProperty('--header-height', `${totalHeight}px`)
  }, [isMobile, hideBreadcrumb, isHub])
}

function BrandLink({ isMobile }: { isMobile: boolean }) {
  const { t } = useTranslation()
  const site = isSiteWorkbench()
  return (
    <Link
      to={site ? ROUTES.BUILD : ROUTES.HOME}
      aria-label={t(site ? 'navigation.workspace' : 'navigation.home')}
      className={`${styles.logoButton} ${isMobile ? styles.logoButtonMobile : styles.logoButtonDesktop}`}
    >
      <img className={styles.logoIcon} src={brandMark} alt="" />
      {!isMobile && (
        <span className={styles.brandText}>
          CompileFlow
          <span className={styles.brandSuffix}>Workbench</span>
        </span>
      )}
      {isMobile && <span className={styles.mobileBrand}>CompileFlow</span>}
    </Link>
  )
}

function useLocalRuntime() {
  const { pathname, search } = useLocation()
  const demo =
    matchesRoute(pathname, ROUTES.BUILD_DESIGNER) &&
    new URLSearchParams(search).get('source') === 'operateProcessCode'
  return demo
    ? { label: 'standalone.sandbox', description: 'standalone.sandboxDetail' }
    : { label: 'studio.local', description: 'studio.localDescription' }
}

function RuntimeContext({ compact = false }: { compact?: boolean }) {
  const { t } = useTranslation()
  const { capabilities, error, refresh } = useExecutionCapabilities()
  const standalone = isStandaloneMode()
  const local = useLocalRuntime()
  const label = standalone
    ? t(local.label)
    : capabilities
      ? t(capabilities.target === 'DURABLE' ? 'studio.durable' : 'studio.process')
      : t(error ? 'studio.unknown' : 'studio.connecting')
  const detail = standalone
    ? t(local.description)
    : capabilities
      ? t(capabilities.environment === 'PREVIEW' ? 'studio.preview' : 'studio.production')
      : t('studio.connectionDescription')
  return (
    <button
      type="button"
      className={styles.runtimeContext}
      data-compact={compact || undefined}
      data-runtime={standalone ? 'local' : (capabilities?.target ?? 'unknown')}
      title={standalone ? detail : `${detail} · ${t('studio.refreshConnection')}`}
      aria-label={`${t('studio.runtime')}: ${label}, ${detail}`}
      onClick={() => void refresh()}
      disabled={standalone}
    >
      <span className={styles.runtimeDot} aria-hidden="true" />
      <span>{label}</span>
    </button>
  )
}

function DesktopNavExtras({ isMobile }: { isMobile: boolean }) {
  return (
    <div
      style={{ display: isMobile ? 'none' : 'contents' }}
      aria-hidden={isMobile}
      inert={isMobile ? true : undefined}
    >
      <NavMenu />
    </div>
  )
}

function WebsiteLink({ mobile = false }: { mobile?: boolean }) {
  const { t } = useTranslation()
  const { language } = useLanguage()
  if (!isSiteWorkbench()) return null
  const label = t('navigation.website')
  return (
    <Button
      href={language === 'zh' ? '/zh/' : '/'}
      target="_blank"
      rel="noopener noreferrer"
      type="text"
      size={mobile ? 'middle' : 'small'}
      icon={<ExportOutlined aria-hidden="true" />}
      aria-label={label}
      title={label}
      block={mobile}
      className={mobile ? styles.drawerGithubButton : styles.iconButton}
    >
      <span className={styles.websiteLabel}>{label}</span>
    </Button>
  )
}

function DesktopUtilityButtons({
  isMobile,
  language,
  onLanguageToggle,
}: {
  isMobile: boolean
  language: string
  onLanguageToggle: () => void
}) {
  const { t } = useTranslation()
  return (
    <div
      style={{ display: isMobile ? 'none' : 'contents' }}
      aria-hidden={isMobile}
      inert={isMobile ? true : undefined}
    >
      <WebsiteLink />
      <Button
        href={GITHUB_URL}
        target="_blank"
        rel="noopener noreferrer"
        type="text"
        size="small"
        icon={<GithubOutlined />}
        className={styles.iconButton}
        aria-label={t('navigation.github')}
      />
      <Button
        type="text"
        size="small"
        icon={<GlobalOutlined />}
        onClick={onLanguageToggle}
        className={styles.iconButton}
        aria-label={t(
          language === 'zh' ? 'navigation.toggleToEnglish' : 'navigation.toggleToChinese'
        )}
      >
        {language === 'zh' ? 'EN' : '中'}
      </Button>
    </div>
  )
}

function UtilityArea({ isMobile, onOpenDrawer }: { isMobile: boolean; onOpenDrawer: () => void }) {
  const { t } = useTranslation()
  return (
    <>
      <div
        style={{ display: isMobile ? 'contents' : 'none' }}
        aria-hidden={!isMobile}
        inert={isMobile ? undefined : true}
      >
        <Button
          type="text"
          icon={<MenuOutlined />}
          onClick={onOpenDrawer}
          aria-label={t('navigation.openMenu')}
        />
      </div>
      <div
        style={{ display: isMobile ? 'none' : 'contents' }}
        aria-hidden={isMobile}
        inert={isMobile ? true : undefined}
      >
        <div className={styles.headerDivider} />
        <AppMenu />
      </div>
    </>
  )
}

function MobileDrawer({
  onSearch,
  open,
  onClose,
}: {
  onSearch: () => void
  open: boolean
  onClose: () => void
}) {
  const { t } = useTranslation()
  return (
    <Drawer
      title={
        <div className={styles.drawerTitle}>
          <img src={brandMark} width={24} height={24} alt="" />
          {t('navigation.drawerTitle')}
        </div>
      }
      placement="right"
      open={open}
      onClose={onClose}
      size="default"
      styles={{ body: { padding: 0 } }}
    >
      <div className={styles.drawerSearch}>
        <GlobalSearchTrigger compact onClick={onSearch} />
      </div>
      <NavMenu mode="vertical" onNavigate={onClose} />
      <div className={styles.drawerSection}>
        <AppMenu />
      </div>
      <div className={styles.drawerSection}>
        <WebsiteLink mobile />
        <Button
          href={GITHUB_URL}
          target="_blank"
          rel="noopener noreferrer"
          type="text"
          icon={<GithubOutlined />}
          block
          className={styles.drawerGithubButton}
        >
          {t('navigation.github')}
        </Button>
      </div>
    </Drawer>
  )
}

function AppBar({ loadExamples, loadProcesses }: AppBarProps) {
  const location = useLocation()
  const { t } = useTranslation()
  const isMobile = useMediaQuery('(max-width: 767px)')
  const [drawerOpen, setDrawerOpen] = useState(false)

  const { language, setLanguage } = useLanguage()
  const isDesignerPage = matchesRoute(location.pathname, ROUTES.BUILD_DESIGNER)
  const isHubRoot = isHubRootPath(location.pathname)
  const hideBreadcrumb = isDesignerPage || isHubRoot

  useHeaderHeight(isMobile, hideBreadcrumb, isHubRoot)

  useEffect(() => {
    setDrawerOpen(false)
  }, [isMobile, location.pathname, location.search])

  const handleLanguageToggle = () => {
    setLanguage(language === 'zh' ? 'en' : 'zh')
  }

  return (
    <Header
      role="banner"
      aria-label={t('navigation.main')}
      className={`${styles.header} ${isHubRoot ? styles.headerHub : ''}`}
      data-surface={isHubRoot ? 'hub' : 'app'}
    >
      <DeferredGlobalSearch
        loadExamples={loadExamples}
        loadProcesses={loadProcesses}
        onOpen={() => setDrawerOpen(false)}
      >
        {(openSearch) => (
          <>
            <div
              className={`${styles.navbarRow} ${isMobile ? styles.navbarRowMobile : styles.navbarRowDesktop}`}
            >
              <BrandLink isMobile={isMobile} />
              <DesktopNavExtras isMobile={isMobile} />
              <RuntimeContext compact={isMobile} />
              {!isMobile && <GlobalSearchTrigger onClick={openSearch} />}
              <div className={styles.rightArea}>
                <DesktopUtilityButtons
                  isMobile={isMobile}
                  language={language}
                  onLanguageToggle={handleLanguageToggle}
                />
                <ThemeToggle />
                <UtilityArea isMobile={isMobile} onOpenDrawer={() => setDrawerOpen(true)} />
              </div>
            </div>

            {!isMobile && !hideBreadcrumb && (
              <div className={styles.breadcrumbBar}>
                <Breadcrumb />
              </div>
            )}

            <MobileDrawer
              open={drawerOpen}
              onClose={() => setDrawerOpen(false)}
              onSearch={openSearch}
            />
          </>
        )}
      </DeferredGlobalSearch>
    </Header>
  )
}

export default AppBar
