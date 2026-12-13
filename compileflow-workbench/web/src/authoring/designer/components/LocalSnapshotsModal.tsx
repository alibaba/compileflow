import { HistoryOutlined, RollbackOutlined } from '@ant-design/icons'
import { App, Button, Empty, Spin, Tag } from 'antd'
import { useLayoutEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'

import { useAppDispatch, useAppSelector } from '@/app/hooks'
import { LocalizedModal as Modal } from '@/shared/components/LocalizedModal'
import { SemanticList, SemanticListItem, SemanticListMeta } from '@/shared/components/page'
import { toError } from '@/shared/errors'
import { useEscapeToClose } from '@/shared/hooks/useEscapeToClose'
import { formatDateTime } from '@/shared/i18n/dateTime'

import type { ProcessSnapshot } from '../api/processStorageTypes'
import type { BeginXmlReplacement } from '../hooks/useXmlDraft'
import { replaceImportedProcess, selectCurrentProcess } from '../store/editorSlice'
import { switchView } from '../store/uiSlice'

interface LocalSnapshotsModalProps {
  beginXmlReplacement: BeginXmlReplacement
  open: boolean
  onClose: () => void
}

function LocalSnapshotsModal({ open, onClose, beginXmlReplacement }: LocalSnapshotsModalProps) {
  const { message } = App.useApp()
  const { t } = useTranslation()
  const dispatch = useAppDispatch()
  const currentProcess = useAppSelector(selectCurrentProcess)
  const documentRequestId = useAppSelector((state) => state.editor.present.documentRequestId)
  const isLocalReady = useAppSelector(
    (state) => !state.editor.present.isLoading && state.editor.present.operateBinding === null
  )
  const processId = currentProcess?.id
  const [loading, setLoading] = useState(false)
  const [snapshots, setSnapshots] = useState<ProcessSnapshot[]>([])
  const loadGeneration = useRef(0)
  useEscapeToClose(open, onClose)

  useLayoutEffect(() => {
    setSnapshots([])
    if (!open || !processId || !documentRequestId || !isLocalReady) {
      setLoading(false)
      return
    }
    const generation = ++loadGeneration.current
    setLoading(true)
    async function loadSnapshots() {
      try {
        const { processStorage } = await import('../api/processStorage')
        const items = await processStorage.getProcessSnapshots(processId!)
        if (generation === loadGeneration.current) {
          setSnapshots(items.filter((item) => item.processId === processId))
        }
      } catch {
        if (generation === loadGeneration.current) {
          message.error(t('designer.localSnapshots.loadFailed'))
        }
      } finally {
        if (generation === loadGeneration.current) setLoading(false)
      }
    }
    void loadSnapshots()
    return () => {
      loadGeneration.current += 1
    }
  }, [open, processId, documentRequestId, isLocalReady, message, t])

  const handleRestore = (snapshot: ProcessSnapshot) => {
    if (
      !open ||
      !currentProcess ||
      !documentRequestId ||
      !isLocalReady ||
      loading ||
      snapshot.processId !== currentProcess.id
    )
      return
    const ownsDocument = dispatch((_dispatch, getState) => {
      const editor = getState().editor.present
      return (
        editor.documentRequestId === documentRequestId &&
        editor.currentProcess?.id === snapshot.processId &&
        !editor.isLoading &&
        editor.operateBinding === null
      )
    })
    if (!ownsDocument) return
    try {
      const replaceXml = beginXmlReplacement()
      if (!replaceXml) {
        onClose()
        message.warning(t('designer.xmlEditor.discardMessage'))
        dispatch(switchView('xml'))
        return
      }
      if (
        !replaceXml(() => {
          dispatch(
            replaceImportedProcess({
              xml: snapshot.definition,
              type: currentProcess.type,
              documentRequestId,
            })
          )
        })
      )
        return
      message.success(t('designer.localSnapshots.restored'))
      onClose()
    } catch (err) {
      message.error(
        t('designer.localSnapshots.restoreFailed', {
          message: toError(err, t('designer.actions.xmlParseFailed')).message,
        })
      )
    }
  }

  return (
    <Modal
      title={
        <span>
          <HistoryOutlined style={{ marginRight: 8 }} />
          {t('designer.localSnapshots.title')}
        </span>
      }
      open={open}
      onCancel={onClose}
      footer={null}
      width={560}
      destroyOnHidden
    >
      {loading ? (
        <div style={{ textAlign: 'center', padding: 32 }}>
          <Spin />
        </div>
      ) : snapshots.length === 0 ? (
        <Empty description={t('designer.localSnapshots.empty')} />
      ) : (
        <SemanticList>
          {snapshots.map((item) => (
            <SemanticListItem
              key={item.id}
              actions={
                <Button
                  type="link"
                  size="small"
                  icon={<RollbackOutlined />}
                  onClick={() => handleRestore(item)}
                  aria-label={t('designer.localSnapshots.restore')}
                >
                  {t('designer.localSnapshots.restore')}
                </Button>
              }
            >
              <SemanticListMeta
                title={<Tag>{formatDateTime(item.createdAt)}</Tag>}
                description={t('designer.localSnapshots.snapshotSize', {
                  chars: item.definition.length,
                })}
              />
            </SemanticListItem>
          ))}
        </SemanticList>
      )}
    </Modal>
  )
}

export default LocalSnapshotsModal
