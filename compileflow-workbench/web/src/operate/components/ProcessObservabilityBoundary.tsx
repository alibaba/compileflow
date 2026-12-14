import { Alert, Button, Spin } from 'antd'
import type { ReactNode } from 'react'
import { useTranslation } from 'react-i18next'
import { Link } from 'react-router-dom'

import { DataPageShell } from '@/shared/components/page'
import { useExecutionCapabilities } from '@/shared/hooks/useExecutionCapabilities'
import { usePageTitle } from '@/shared/hooks/usePageTitle'
import { hasProcessObservability } from '@/shared/navigation/executionNavigation'
import { ROUTES } from '@/shared/navigation/routes'

/** Process invocation evidence must never be presented as Durable run evidence. */
export function ProcessObservabilityBoundary({
  children,
  titleKey,
  pageTitleKey,
}: {
  children: ReactNode
  titleKey: string
  pageTitleKey: string
}) {
  usePageTitle(pageTitleKey)
  const { t } = useTranslation()
  const { capabilities, error, refresh } = useExecutionCapabilities()
  if (hasProcessObservability(capabilities?.target)) return <>{children}</>
  return (
    <DataPageShell accent="operate" eyebrow={t('nav.operate')} title={t(titleKey)}>
      {capabilities?.target === 'DURABLE' ? (
        <Alert
          type="info"
          showIcon
          title={t('studio.processEvidenceOnly')}
          description={t('studio.durableEvidenceDescription')}
          action={<Link to={ROUTES.OPERATE_DURABLE_RUNS}>{t('studio.execution')}</Link>}
        />
      ) : error ? (
        <Alert
          type="warning"
          showIcon
          title={error.message}
          action={
            <Button size="small" onClick={() => void refresh()}>
              {t('common.retry')}
            </Button>
          }
        />
      ) : (
        <div role="status">
          <Spin size="small" /> {t('studio.connectionDescription')}
        </div>
      )}
    </DataPageShell>
  )
}
