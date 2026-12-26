import {
  ArrowRightOutlined,
  BranchesOutlined,
  DownloadOutlined,
  PlusOutlined,
  UploadOutlined,
  SearchOutlined,
  CloseOutlined,
} from '@ant-design/icons'
import { Alert, App, Button, Space, Spin } from 'antd'
import type { ChangeEvent } from 'react'
import { useCallback, useEffect, useId, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import type { NavigateFunction } from 'react-router-dom'
import { useNavigate } from 'react-router-dom'

import { HubPanel, HubSurface } from '@/shared/components/page'
import { StudioStage } from '@/shared/components/page/StudioStage'
import { isSiteWorkbench } from '@/shared/config/siteEntry'
import type { ProcessModelType } from '@/shared/contracts'
import { toError } from '@/shared/errors'
import { readUtf8File } from '@/shared/fileText'
import { usePageTitle } from '@/shared/hooks/usePageTitle'
import { formatDate } from '@/shared/i18n/dateTime'
import { createLogger } from '@/shared/logging/logger'
import {
  openDesignerFromExample,
  openDesignerFromTemplate,
  openDesignerFromWorkspaceProcess,
  openNewDesigner,
} from '@/shared/navigation/designerNavigation'
import { ROUTES } from '@/shared/navigation/routes'
import { FlowPreview } from '@/shared/processes/presentation/FlowPreview'

import { BUILT_IN_TEMPLATES, ensureBuiltInTemplates } from '../designer/api/builtInTemplates'
import {
  exportAllData,
  processStorage,
  importData,
  type WorkbenchDataExport,
} from '../designer/api/processStorage'
import type { ProcessTemplate, StoredProcess } from '../designer/api/processStorageTypes'

import styles from './Workspace.module.css'

const logger = createLogger('Workspace')

interface RecentProject {
  id: string
  name: string
  type: ProcessModelType
  lastModified: number
  definition: string
}

function toRecentProject(
  process: Pick<StoredProcess, 'id' | 'name' | 'type' | 'updatedAt' | 'definition'>
): RecentProject {
  return {
    id: process.id,
    name: process.name,
    type: process.type,
    lastModified: process.updatedAt,
    definition: process.definition,
  }
}

function downloadWorkbenchData(data: WorkbenchDataExport): void {
  const json = JSON.stringify(data, null, 2)
  const blob = new Blob([json], { type: 'application/json' })
  const url = URL.createObjectURL(blob)
  const anchor = document.createElement('a')
  anchor.href = url
  anchor.download = `compileflow-workbench-${Date.now()}.json`
  anchor.click()
  URL.revokeObjectURL(url)
}

function useWorkspaceData() {
  const { t } = useTranslation()
  const [allProjects, setAllProjects] = useState<RecentProject[]>([])
  const [templates, setTemplates] = useState<ProcessTemplate[]>([])
  const [error, setError] = useState(false)
  const [loading, setLoading] = useState(true)
  const requestGeneration = useRef(0)

  const loadWorkspace = useCallback(async () => {
    const generation = ++requestGeneration.current
    try {
      setLoading(true)
      setError(false)
      const [allProcesses, loadedTemplates] = await Promise.all([
        processStorage.listProcesses(),
        ensureBuiltInTemplates(),
      ])

      if (generation === requestGeneration.current) {
        setAllProjects(
          allProcesses.map(toRecentProject).sort((a, b) => b.lastModified - a.lastModified)
        )
        setTemplates(loadedTemplates)
      }
    } catch (error) {
      if (generation !== requestGeneration.current) return
      setError(true)
      logger.error('Failed to load workspace data', toError(error))
    } finally {
      if (generation === requestGeneration.current) setLoading(false)
    }
  }, [])

  useEffect(() => {
    void loadWorkspace()
    return () => {
      requestGeneration.current += 1
    }
  }, [loadWorkspace])

  return {
    error,
    errorMessage: t('error.loadFailed'),
    loading,
    allProjects,
    reload: loadWorkspace,
    templates,
  }
}

function useWorkspaceActions(navigate: NavigateFunction, reload: () => Promise<void>) {
  const { message } = App.useApp()
  const { t } = useTranslation()
  const fileInputRef = useRef<HTMLInputElement | null>(null)

  const handleNewBpmn = useCallback(() => {
    openNewDesigner(navigate, { modelType: 'bpmn' })
  }, [navigate])

  const handleNewTbbpm = useCallback(() => {
    openNewDesigner(navigate, { modelType: 'tbbpm' })
  }, [navigate])

  const handleEditExample = useCallback(() => {
    openDesignerFromExample(navigate, { modelType: 'tbbpm', exampleId: 'learn.tbbpm.parallel' })
  }, [navigate])

  const handleBrowseExamples = useCallback(() => {
    void navigate(ROUTES.LEARN_EXAMPLES)
  }, [navigate])

  const handleOpenRecent = useCallback(
    (project: RecentProject) => {
      openDesignerFromWorkspaceProcess(navigate, {
        processId: project.id,
        modelType: project.type,
      })
    },
    [navigate]
  )

  const handleUseTemplate = useCallback(
    (template: ProcessTemplate) => {
      openDesignerFromTemplate(navigate, {
        modelType: template.type,
        templateId: template.id,
      })
    },
    [navigate]
  )

  const handleExportAll = useCallback(async () => {
    try {
      downloadWorkbenchData(await exportAllData())
      void message.success(t('workspace.exportSuccess'))
    } catch (error) {
      logger.error('Workspace export failed', toError(error))
      void message.error(t('workspace.exportFailed'))
    }
  }, [t])

  const handleImportData = useCallback(() => {
    fileInputRef.current?.click()
  }, [])

  const handleFileChange = useCallback(
    async (event: ChangeEvent<HTMLInputElement>) => {
      const file = event.target.files?.[0]
      if (!file) return

      try {
        const data: unknown = JSON.parse(await readUtf8File(file))
        const result = await importData(data)
        const summary = result.skippedAtCapacity
          ? t('workspace.importHistoryFull', { ...result })
          : t('workspace.importSummary', { ...result })
        if (result.skippedAtCapacity) {
          void message.warning(summary, 8)
        } else if (result.failed > 0) {
          if (result.success > 0 || result.skipped > 0) void message.warning(summary)
          else void message.error(summary)
        } else if (result.success > 0) {
          void message.success(summary)
        } else {
          void message.info(summary)
        }
        if (result.success > 0) await reload()
      } catch (error) {
        logger.error('Workspace import failed', toError(error))
        void message.error(t('workspace.importFailed'))
      }

      if (fileInputRef.current) {
        fileInputRef.current.value = ''
      }
    },
    [reload, t]
  )

  return {
    fileInputRef,
    handleBrowseExamples,
    handleEditExample,
    handleExportAll,
    handleFileChange,
    handleImportData,
    handleNewBpmn,
    handleNewTbbpm,
    handleOpenRecent,
    handleUseTemplate,
  }
}

function LibraryFolder() {
  const id = useId()
  return (
    <svg className={styles.folder} viewBox="0 0 220 164" fill="none" aria-hidden="true">
      <defs>
        <linearGradient id={`${id}-glass`} x2="0.85" y2="1">
          <stop stopColor="#b9e3ff" />
          <stop offset="0.38" stopColor="#9084ff" />
          <stop offset="1" stopColor="#4a30dd" />
        </linearGradient>
        <linearGradient id={`${id}-paper`} x2="0.5" y2="1">
          <stop stopColor="#fff" />
          <stop offset="1" stopColor="#b5bfff" />
        </linearGradient>
        <radialGradient id={`${id}-shadow`}>
          <stop stopColor="#5c48ef" stopOpacity=".36" />
          <stop offset="1" stopColor="#6047fc" stopOpacity="0" />
        </radialGradient>
      </defs>
      <g stroke="#847ffc" strokeOpacity=".24">
        <path d="M0 106l74-35m-66 58 105-49m-71 76 176-82m-121 85 112-52M43 60l157 74M7 76l172 81M0 102l129 61" />
        <circle cx="38" cy="111" r="3" fill="#7263fe" />
        <circle cx="187" cy="89" r="3" fill="#26cbbc" />
      </g>
      <ellipse
        cx="111"
        cy="120"
        rx="82"
        ry="22"
        transform="rotate(-24 111 120)"
        fill={`url(#${id}-shadow)`}
      />
      <g transform="translate(45 67) skewY(-25)" strokeLinejoin="round">
        <path
          d="M0 10Q0 0 10 0H34Q39 0 42 5L46 11H96Q105 11 105 20V90H22Q0 77 0 67Z"
          fill={`url(#${id}-glass)`}
          stroke="#a5adff"
          strokeWidth="2"
        />
        <path d="M3 12Q3 3 12 3H34L45 15H99Q105 15 106 22V88H22Q3 76 3 65Z" fill="#4a34db" />
        <g className={styles.files}>
          <rect
            x="11"
            y="5"
            width="90"
            height="66"
            rx="7"
            fill="#82eee9"
            stroke="#cdffff"
            strokeWidth="2"
          />
          <rect
            x="19"
            y="14"
            width="90"
            height="67"
            rx="7"
            fill={`url(#${id}-paper)`}
            stroke="#fff"
            strokeWidth="2"
          />
          <path d="M30 26H54M30 34H84" stroke="#abb4ff" strokeWidth="4" strokeLinecap="round" />
        </g>
        <path
          d="M18 78L26 38Q28 30 36 30H121Q132 30 130 41L121 83Q119 93 109 93H26Q15 93 18 78Z"
          fill={`url(#${id}-glass)`}
          fillOpacity=".94"
          stroke="#d7dfff"
          strokeWidth="2"
        />
        <path d="M21 81L30 40Q31 35 37 35H122" stroke="#fff" strokeOpacity=".65" />
        <g transform="translate(62 51) skewX(-12)" stroke="#fff" strokeWidth="2.8">
          <path d="M0 10H11V0H23M11 10V20H23" />
          <circle cx="0" cy="10" r="4" fill="#bfffff" />
          <circle cx="23" cy="0" r="4" fill="#fff" />
          <circle cx="23" cy="20" r="4" fill="#fff" />
        </g>
      </g>
    </svg>
  )
}

function WorkspaceHeader({
  actions,
  projects,
}: {
  actions: ReturnType<typeof useWorkspaceActions>
  projects: RecentProject[] | null
}) {
  const { t } = useTranslation()
  const recent = projects?.[0]
  const siteReady = isSiteWorkbench() && projects !== null
  return (
    <StudioStage className={styles.workspaceStage} variant="workspace">
      <div className={styles.stageCopy}>
        <h1>{t('studio.workspaceTitle')}</h1>
        <p>{t('workspace.subtitle')}</p>
        <div className={styles.stageActions}>
          <Button
            type={siteReady ? 'default' : 'primary'}
            size="large"
            icon={<PlusOutlined />}
            onClick={actions.handleNewTbbpm}
          >
            {t('workspace.newTbbpm')}
          </Button>
          <Button size="large" icon={<PlusOutlined />} onClick={actions.handleNewBpmn}>
            {t('workspace.newBpmn')}
          </Button>
          <Button type="text" size="large" onClick={actions.handleBrowseExamples}>
            {t('workspace.browseExamplesAction')} <ArrowRightOutlined aria-hidden="true" />
          </Button>
        </div>
      </div>
      <div className={styles.workspaceSignal}>
        <LibraryFolder />
        <div className={styles.workspaceSignalHead}>
          <span>{t('studio.localLibrary')}</span>
          {projects !== null && <strong>{projects.length}</strong>}
        </div>
        {recent || siteReady ? (
          <button
            type="button"
            className={styles.resumeDocument}
            data-featured={siteReady || undefined}
            onClick={recent ? () => actions.handleOpenRecent(recent) : actions.handleEditExample}
          >
            <span className={styles.resumeCopy}>
              <span>{t(recent ? 'studio.resume' : 'landing.editExample')}</span>
              <strong>{recent ? recent.name : t('landing.parallel')}</strong>
              {recent && (
                <span>
                  {recent.type} · {formatDate(recent.lastModified)}
                </span>
              )}
            </span>
            <ArrowRightOutlined aria-hidden="true" />
          </button>
        ) : (
          <div>{t(projects === null ? 'studio.libraryPending' : 'studio.workspaceEmpty')}</div>
        )}
      </div>
    </StudioStage>
  )
}

function WorkspaceSectionHeader({
  onExportAll,
  onImportData,
}: {
  onExportAll: () => void
  onImportData: () => void
}) {
  const { t } = useTranslation()

  return (
    <div className={styles.sectionHeader}>
      <h2 className={styles.sectionTitle}>{t('workspace.myWork')}</h2>
      <Space size="small">
        <Button type="text" icon={<DownloadOutlined />} onClick={onExportAll}>
          {t('workspace.exportAll')}
        </Button>
        <Button icon={<UploadOutlined />} onClick={onImportData}>
          {t('workspace.importData')}
        </Button>
      </Space>
    </div>
  )
}

function FlowDocumentCard({
  xml,
  modelType,
  title,
  description,
  action,
  activateLabel,
  onOpen,
  builtIn,
}: {
  xml: string
  modelType: ProcessModelType
  title: string
  description?: string
  action: string
  activateLabel: string
  onOpen: () => void
  builtIn?: boolean
}) {
  return (
    <li data-model={modelType}>
      <button
        type="button"
        className={styles.documentCard}
        onClick={onOpen}
        aria-label={activateLabel}
      >
        <span className={styles.thumbnail} data-built-in={builtIn || undefined}>
          <FlowPreview xml={xml} modelType={modelType} />
          <span className={styles.modelBadge}>{modelType}</span>
        </span>
        <span className={styles.cardCopy}>
          <span className={styles.cardTitle}>{title}</span>
          {description && <span>{description}</span>}
          <span className={styles.cardAction}>
            {action} <ArrowRightOutlined />
          </span>
        </span>
      </button>
    </li>
  )
}

function FlowSearch({ value, onChange }: { value: string; onChange: (value: string) => void }) {
  const { t } = useTranslation()
  const inputRef = useRef<HTMLInputElement>(null)

  return (
    <div className={styles.documentSearch}>
      <SearchOutlined aria-hidden="true" />
      <input
        ref={inputRef}
        value={value}
        onChange={(event) => onChange(event.target.value)}
        placeholder={t('studio.findFlow')}
        aria-label={t('studio.findFlow')}
      />
      {value && (
        <button
          type="button"
          aria-label={t('common.clear')}
          title={t('common.clear')}
          onClick={() => {
            onChange('')
            inputRef.current?.focus()
          }}
        >
          <CloseOutlined aria-hidden="true" />
        </button>
      )}
    </div>
  )
}

function RecentProjectsPanel({
  allProjects,
  onOpenRecent,
}: {
  allProjects: RecentProject[]
  onOpenRecent: (project: RecentProject) => void
}) {
  const { t } = useTranslation()
  const [view, setView] = useState<'list' | 'grid'>('list')
  const [showAll, setShowAll] = useState(false)
  const [query, setQuery] = useState('')
  const [limit, setLimit] = useState(30)
  const term = query.trim().toLocaleLowerCase()
  const recent = allProjects.slice(0, 10)
  const filtered = (showAll ? allProjects : recent).filter(
    (project) =>
      !term ||
      [project.name, project.id, project.type].some((value) =>
        value.toLocaleLowerCase().includes(term)
      )
  )
  return (
    <section>
      <div className={styles.libraryHeading}>
        <h3>{t('workspace.myProcesses')}</h3>
        <span>{t('studio.localDrafts')}</span>
      </div>
      {allProjects.length === 0 ? (
        <div className={styles.emptyShelf}>
          <span className={styles.documentGlyph} aria-hidden="true">
            <BranchesOutlined />
          </span>
          <div>
            <strong>{t('workspace.noRecentProjects')}</strong>
            <p>{t('workspace.emptyShelfHint')}</p>
          </div>
        </div>
      ) : (
        <>
          <div className={styles.documentToolbar}>
            <FlowSearch
              value={query}
              onChange={(next) => {
                // Start a new search across the library; an explicit filter choice remains authoritative.
                if (!term && next.trim()) setShowAll(true)
                setQuery(next)
                setLimit(30)
              }}
            />
            <div
              className={styles.documentFilters}
              role="group"
              aria-label={t('studio.documentFilter')}
            >
              <button
                type="button"
                aria-pressed={!showAll}
                onClick={() => {
                  setShowAll(false)
                  setLimit(30)
                }}
              >
                {t('workspace.recentProjects')} <small>{recent.length}</small>
              </button>
              <button
                type="button"
                aria-pressed={showAll}
                onClick={() => {
                  setShowAll(true)
                  setLimit(30)
                }}
              >
                {t('studio.allFlows')} <small>{allProjects.length}</small>
              </button>
            </div>
            <div
              className={styles.documentFilters}
              role="group"
              aria-label={t('studio.documentView')}
            >
              <button type="button" aria-pressed={view === 'list'} onClick={() => setView('list')}>
                {t('studio.listView')}
              </button>
              <button type="button" aria-pressed={view === 'grid'} onClick={() => setView('grid')}>
                {t('studio.gridView')}
              </button>
            </div>
          </div>
          <p className={styles.documentResultCount} role="status">
            {filtered.length
              ? t('studio.flowResults', {
                  shown: Math.min(filtered.length, limit),
                  total: filtered.length,
                })
              : t('studio.noFlows')}
          </p>
          <ul
            className={view === 'grid' ? styles.documentGrid : styles.documentList}
            hidden={!filtered.length}
          >
            {filtered.slice(0, limit).map((project) =>
              view === 'grid' ? (
                <FlowDocumentCard
                  key={project.id}
                  xml={project.definition}
                  modelType={project.type}
                  title={project.name}
                  description={formatDate(project.lastModified)}
                  action={t('workspace.open')}
                  activateLabel={`${t('workspace.open')} ${project.name}`}
                  onOpen={() => onOpenRecent(project)}
                />
              ) : (
                <li key={project.id} data-model={project.type}>
                  <button
                    type="button"
                    className={styles.documentRow}
                    aria-label={`${t('workspace.open')} ${project.name}`}
                    onClick={() => onOpenRecent(project)}
                  >
                    <span className={styles.documentGlyph} aria-hidden="true">
                      <BranchesOutlined />
                    </span>
                    <strong>{project.name}</strong>
                    <span className={styles.rowModel}>{project.type}</span>
                    <span className={styles.rowDate}>{formatDate(project.lastModified)}</span>
                    <ArrowRightOutlined aria-hidden="true" />
                  </button>
                </li>
              )
            )}
          </ul>
          {filtered.length > limit && (
            <Button onClick={() => setLimit((value) => value + 30)}>
              {t('studio.moreElements', { count: filtered.length - limit })}
            </Button>
          )}
        </>
      )}
    </section>
  )
}

function TemplatesPanel({
  onUseTemplate,
  templates,
}: {
  onUseTemplate: (template: ProcessTemplate) => void
  templates: ProcessTemplate[]
}) {
  const { t } = useTranslation()
  return (
    <section>
      <div className={styles.libraryHeading}>
        <h3>{t('workspace.quickTemplates')}</h3>
        <span>{t('workspace.templateGalleryHint')}</span>
      </div>
      <ul className={styles.documentGrid}>
        {templates.map((template) => {
          const nameKey = `workspace.template.${template.id}.name`
          const descriptionKey = `workspace.template.${template.id}.description`
          const translatedName = t(nameKey)
          const translatedDescription = t(descriptionKey)
          const name = translatedName === nameKey ? template.name : translatedName
          const description =
            translatedDescription === descriptionKey ? template.description : translatedDescription
          return (
            <FlowDocumentCard
              key={template.id}
              builtIn={BUILT_IN_TEMPLATES.includes(template)}
              xml={template.content}
              modelType={template.type}
              title={name}
              description={description}
              action={t('workspace.use')}
              activateLabel={`${t('workspace.use')} ${name} ${template.type}`}
              onOpen={() => onUseTemplate(template)}
            />
          )
        })}
      </ul>
    </section>
  )
}

function WorkspaceLists({
  onOpenRecent,
  onUseTemplate,
  allProjects,
  templates,
}: {
  onOpenRecent: (project: RecentProject) => void
  onUseTemplate: (template: ProcessTemplate) => void
  allProjects: RecentProject[]
  templates: ProcessTemplate[]
}) {
  return (
    <div className={styles.library}>
      <RecentProjectsPanel allProjects={allProjects} onOpenRecent={onOpenRecent} />
      <TemplatesPanel templates={templates} onUseTemplate={onUseTemplate} />
    </div>
  )
}

function Workspace() {
  usePageTitle('pageTitle.build.workspace')
  const { t } = useTranslation()
  const navigate = useNavigate()
  const { error, errorMessage, loading, allProjects, reload, templates } = useWorkspaceData()
  const actions = useWorkspaceActions(navigate, reload)

  return (
    <HubSurface className={`${styles.workspaceContainer} stagger-1`}>
      <input
        ref={actions.fileInputRef}
        type="file"
        accept=".json"
        aria-label={t('workspace.importFileLabel')}
        style={{ display: 'none' }}
        onChange={actions.handleFileChange}
      />

      <WorkspaceHeader actions={actions} projects={loading || error ? null : allProjects} />
      {error && (
        <Alert
          type="error"
          showIcon
          title={errorMessage}
          action={<Button onClick={() => void reload()}>{t('common.retry')}</Button>}
        />
      )}
      {loading ? (
        <div role="status" aria-live="polite" aria-busy="true">
          <Space>
            <Spin size="small" aria-hidden="true" />
            <span>{t('common.loading')}</span>
          </Space>
        </div>
      ) : null}
      {!loading && !error && (
        <HubPanel>
          <WorkspaceSectionHeader
            onExportAll={actions.handleExportAll}
            onImportData={actions.handleImportData}
          />
          <WorkspaceLists
            allProjects={allProjects}
            templates={templates}
            onOpenRecent={actions.handleOpenRecent}
            onUseTemplate={actions.handleUseTemplate}
          />
        </HubPanel>
      )}
    </HubSurface>
  )
}

export default Workspace
