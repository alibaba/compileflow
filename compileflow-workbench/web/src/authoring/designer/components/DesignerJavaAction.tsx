import type { Graph } from '@antv/x6'
import { Alert, Button, Modal } from 'antd'
import { lazy, Suspense, useState } from 'react'
import { useTranslation } from 'react-i18next'

import { useAppDispatch, useAppSelector } from '@/app/hooks'
import { useMediaQuery } from '@/shared/hooks/useMediaQuery'
import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'

import { selectHasPendingFieldDrafts, switchView } from '../store/uiSlice'

import { SuspenseFallback } from './LoadingFeedback'

const DesignerJavaGuide = /* @__PURE__ */ lazy(() => import('./DesignerJavaGuide'))

interface JavaActionProps {
  flow: UnifiedProcessDefinition
  graph: Graph | null
  dirtyXml: boolean
  blocked: boolean
  onValidate: () => void
}

export function DesignerJavaAction({
  flow,
  graph,
  dirtyXml,
  blocked,
  onValidate,
}: JavaActionProps) {
  const { t } = useTranslation()
  const compact = useMediaQuery('(max-width: 575px)')
  const label = t('standalone.javaTab')
  const dispatch = useAppDispatch()
  const pendingFields = useAppSelector(selectHasPendingFieldDrafts)
  // A background save replaces the process object to update timestamps. Only a content
  // mutation (or a new document, keyed by the caller) should invalidate the downloaded file.
  const changeToken = useAppSelector((state) => state.editor.present.changeToken)
  const [source, setSource] = useState<{
    flow: UnifiedProcessDefinition
    changeToken: string | null
  } | null>(null)
  const close = () => setSource(null)
  const issue = dirtyXml
    ? t('standalone.designerJava.pendingXml')
    : pendingFields
      ? t('standalone.designerJava.pendingFields')
      : blocked || source?.changeToken !== changeToken
        ? t('standalone.designerJava.changed')
        : null
  return (
    <>
      <Button
        size="small"
        type="link"
        aria-label={label}
        title={label}
        style={{ alignSelf: 'center', paddingInline: 5 }}
        onClick={() => setSource({ flow, changeToken })}
      >
        {compact ? 'Java' : label}
      </Button>
      <Modal
        width={760}
        title={t('standalone.designerJava.title')}
        open={!!source}
        onCancel={close}
        footer={null}
        destroyOnHidden
        styles={{ body: { maxHeight: '72dvh', overflow: 'auto' } }}
        centered
      >
        {source &&
          (issue ? (
            <Alert
              type="warning"
              showIcon
              title={issue}
              action={
                dirtyXml && (
                  <Button
                    onClick={() => {
                      close()
                      dispatch(switchView('xml'))
                    }}
                  >
                    {t('designer.view.code')}
                  </Button>
                )
              }
            />
          ) : (
            <Suspense fallback={<SuspenseFallback />}>
              <DesignerJavaGuide
                flow={source.flow}
                graph={graph}
                onClose={close}
                onValidate={onValidate}
              />
            </Suspense>
          ))}
      </Modal>
    </>
  )
}
