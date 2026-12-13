import {
  ArrowRightOutlined,
  BookOutlined,
  BranchesOutlined,
  DashboardOutlined,
} from '@ant-design/icons'
import { Button } from 'antd'
import { useState, type ReactNode } from 'react'
import { useTranslation } from 'react-i18next'
import { useNavigate } from 'react-router-dom'

import { HubAction, HubActionGrid, HubSection, HubSurface } from '@/shared/components/page'
import { StudioStage } from '@/shared/components/page/StudioStage'
import { isStandaloneMode } from '@/shared/config/buildConfig'
import { usePageTitle } from '@/shared/hooks/usePageTitle'
import { openDesignerFromTemplate } from '@/shared/navigation/designerNavigation'
import {
  createLearnExampleDetailPath,
  createLearnExamplesPath,
  ROUTES,
} from '@/shared/navigation/routes'
import { usePreviewGraph } from '@/shared/processes/presentation/FlowPreview'
import { FlowScene } from '@/shared/processes/presentation/FlowScene'
import { layoutScene } from '@/shared/processes/presentation/sceneLayout'
import {
  DEFAULT_TBBPM_WITH_NODES_XML,
  TBBPM_GREETING_TEMPLATE_ID,
} from '@/shared/processes/tbbpmTemplates'

import styles from './HomePage.module.css'

interface WorkspaceItem {
  key: string
  icon: ReactNode
  accent: 'learn' | 'build' | 'operate'
  titleKey: string
  descKey: string
  actionKey: string
  onClick: () => void
}

const greetingNotes = new Map([
  ['start', 'home.starterInput'],
  ['scriptTask', 'home.starterScript'],
  ['end', 'home.starterOutput'],
])

function GreetingPreview() {
  const { t } = useTranslation()
  const { graph, status } = usePreviewGraph(DEFAULT_TBBPM_WITH_NODES_XML, 'TBBPM')
  const [selected, setSelected] = useState<string>()
  const node = graph?.nodes.find((n) => n.id === selected)
  const note = node && greetingNotes.get(node.type)
  const title = t('workspace.template.tpl-2.name')
  return (
    <div className={styles.starterPreview}>
      <div className={styles.previewTitle}>
        <span>{title}</span>
        <span>{t('home.starterPreviewKind')}</span>
      </div>
      <div className={styles.preview} data-flow-preview={status}>
        {graph?.nodes.length ? (
          <FlowScene
            graph={graph}
            scene={layoutScene(graph)}
            label={title}
            selectedId={selected}
            onSelect={(id) => setSelected(id === selected ? undefined : id)}
            playing={false}
          />
        ) : (
          t(status === 'loading' ? 'workspace.previewLoading' : 'workspace.previewUnavailable')
        )}
      </div>
      <div className={styles.previewFoot} role="status">
        {t(note ?? 'home.starterPreviewNote')}
      </div>
    </div>
  )
}

const HomePage = () => {
  usePageTitle('pageTitle.learnHome')
  const navigate = useNavigate()
  const { t } = useTranslation()
  const standalone = isStandaloneMode()

  const workspaces: WorkspaceItem[] = [
    {
      key: 'learn',
      icon: <BookOutlined />,
      accent: 'learn',
      titleKey: 'feature.learn.title',
      descKey: 'feature.learn.desc',
      actionKey: 'feature.learn.action',
      onClick: () => navigate(createLearnExamplesPath()),
    },
    {
      key: 'build',
      icon: <BranchesOutlined />,
      accent: 'build',
      titleKey: 'feature.workspace.title',
      descKey: standalone ? 'standalone.buildDescription' : 'feature.workspace.desc',
      actionKey: 'feature.workspace.action',
      onClick: () => navigate(ROUTES.BUILD),
    },
    {
      key: 'operate',
      icon: <DashboardOutlined />,
      accent: 'operate',
      titleKey: 'feature.ops.title',
      descKey: 'feature.ops.desc',
      actionKey: 'feature.ops.action',
      onClick: () => navigate(ROUTES.OPERATE),
    },
  ]

  return (
    <HubSurface className="fade-in">
      <StudioStage className={styles.starter} variant="workspace">
        <div className={styles.starterCopy}>
          <span className={styles.eyebrow}>{t('home.starterEyebrow')}</span>
          <h1>{t('home.starterTitle')}</h1>
          <p>{t('home.starterDescription')}</p>
          <div className={styles.starterActions}>
            <Button
              type="primary"
              size="large"
              icon={<BranchesOutlined />}
              onClick={() =>
                openDesignerFromTemplate(navigate, {
                  templateId: TBBPM_GREETING_TEMPLATE_ID,
                  modelType: 'TBBPM',
                })
              }
            >
              {t('home.starterAction')} <ArrowRightOutlined />
            </Button>
            <Button size="large" onClick={() => navigate(createLearnExamplesPath())}>
              {t('home.docs')}
            </Button>
            {standalone && (
              <Button
                onClick={() =>
                  navigate(createLearnExampleDetailPath('learn.bpmn.branch-selection'))
                }
              >
                {t('standalone.tryRouting')}
              </Button>
            )}
          </div>
        </div>
        <GreetingPreview />
      </StudioStage>

      <HubSection title={t('home.features')}>
        <HubActionGrid>
          {workspaces
            .filter((item) => !standalone || item.key !== 'operate')
            .map((item) => (
              <HubAction
                key={item.key}
                icon={item.icon}
                accent={item.accent}
                title={t(item.titleKey)}
                description={t(item.descKey)}
                action={
                  <>
                    {t(item.actionKey)} <ArrowRightOutlined />
                  </>
                }
                onClick={item.onClick}
              />
            ))}
        </HubActionGrid>
      </HubSection>
    </HubSurface>
  )
}

export default HomePage
