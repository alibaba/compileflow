import { ArrowRightOutlined } from '@ant-design/icons'
import { useTranslation } from 'react-i18next'
import { useNavigate } from 'react-router-dom'

import { HeroBanner } from '@/shared/components/HeroBanner'
import { HubFeature, HubFeatureRail, HubSection, HubSurface } from '@/shared/components/page'
import { isStandaloneMode } from '@/shared/config/buildConfig'
import { usePageTitle } from '@/shared/hooks/usePageTitle'
import {
  createLearnExampleDetailPath,
  createLearnExamplesPath,
  ROUTES,
} from '@/shared/navigation/routes'

interface WorkspaceItem {
  key: string
  index: string
  accent: 'learn' | 'build' | 'operate'
  titleKey: string
  descKey: string
  actionKey: string
  onClick: () => void
}

const HomePage = () => {
  usePageTitle('pageTitle.home')
  const navigate = useNavigate()
  const { t } = useTranslation()
  const standalone = isStandaloneMode()

  const workspaces: WorkspaceItem[] = [
    {
      key: 'learn',
      index: '01',
      accent: 'learn',
      titleKey: 'feature.learn.title',
      descKey: 'feature.learn.desc',
      actionKey: 'feature.learn.action',
      onClick: () => navigate(createLearnExamplesPath()),
    },
    {
      key: 'build',
      index: '02',
      accent: 'build',
      titleKey: 'feature.workspace.title',
      descKey: standalone ? 'standalone.buildDescription' : 'feature.workspace.desc',
      actionKey: 'feature.workspace.action',
      onClick: () => navigate(ROUTES.BUILD),
    },
    {
      key: 'operate',
      index: '03',
      accent: 'operate',
      titleKey: 'feature.ops.title',
      descKey: 'feature.ops.desc',
      actionKey: 'feature.ops.action',
      onClick: () => navigate(ROUTES.OPERATE),
    },
  ]

  return (
    <HubSurface className="fade-in">
      <HeroBanner
        variant="learn"
        layout="split"
        tone="cinematic"
        eyebrow={t('home.eyebrow')}
        title={t(standalone ? 'standalone.title' : 'home.title')}
        subtitle={t(standalone ? 'standalone.subtitle' : 'home.subtitle')}
        showSilhouette
        primaryAction={{
          labelKey: 'home.start',
          label: t(standalone ? 'standalone.tryRouting' : 'home.start'),
          onClick: () =>
            navigate(
              standalone
                ? createLearnExampleDetailPath('learn.bpmn.branch-selection')
                : ROUTES.BUILD
            ),
          type: 'primary',
        }}
        secondaryAction={{
          labelKey: 'home.docs',
          label: t('home.docs'),
          onClick: () => navigate(createLearnExamplesPath()),
          type: 'secondary',
        }}
      />

      <HubSection
        title={t(standalone ? 'standalone.features' : 'home.features')}
        description={t(standalone ? 'standalone.featuresDesc' : 'home.featuresDesc')}
      >
        <HubFeatureRail>
          {workspaces
            .filter((item) => !standalone || item.key !== 'operate')
            .map((item) => (
              <HubFeature
                key={item.key}
                index={item.index}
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
        </HubFeatureRail>
      </HubSection>
    </HubSurface>
  )
}

export default HomePage
