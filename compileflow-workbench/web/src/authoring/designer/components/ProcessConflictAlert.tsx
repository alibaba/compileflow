import { Alert, App, Button, Space } from 'antd'
import { useLayoutEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'

import { useAppDispatch, useAppSelector } from '@/app/hooks'

import { loadOperateProcess, loadProcess, saveLocalCopy } from '../store/editorSlice'

/** Conflict recovery is explicit: retaining edits never advances their persistence revision. */
export function ProcessConflictAlert({
  xml,
  applyXml,
}: {
  xml: string | null
  applyXml: () => boolean
}) {
  const { t } = useTranslation()
  const { modal, message } = App.useApp()
  const dispatch = useAppDispatch()
  const editor = useAppSelector((state) => state.editor.present)
  const [copying, setCopying] = useState(false)
  const { conflict, currentProcess, documentRequestId, operateBinding } = editor
  const mounted = useRef(false)
  const copyRequestId = useRef<string | null>(null)
  const reloadConfirmation = useRef<ReturnType<typeof modal.confirm> | null>(null)
  const abortReload = useRef<(() => void) | null>(null)
  useLayoutEffect(() => {
    mounted.current = true
    setCopying(false)
    return () => {
      mounted.current = false
      copyRequestId.current = null
      abortReload.current?.()
      abortReload.current = null
      reloadConfirmation.current?.destroy()
      reloadConfirmation.current = null
    }
  }, [documentRequestId])
  if (!conflict || !currentProcess) return null

  const ownsDocument = () =>
    mounted.current &&
    documentRequestId !== null &&
    dispatch((_dispatch, getState) => {
      const current = getState().editor.present
      return (
        !current.isLoading &&
        current.activeContentRequestId === null &&
        current.documentRequestId === documentRequestId
      )
    })

  const canExport = xml !== null && xml.trim().length > 0
  const exportEdits = () => {
    if (!canExport || xml === null) return
    const url = URL.createObjectURL(new Blob([xml], { type: 'application/xml;charset=utf-8' }))
    const anchor = document.createElement('a')
    anchor.href = url
    anchor.download = `${currentProcess.name}_${currentProcess.type.toLowerCase()}.xml`
    anchor.click()
    URL.revokeObjectURL(url)
  }
  const copyEdits = async () => {
    if (copyRequestId.current !== null || !ownsDocument() || !applyXml()) return
    copyRequestId.current = documentRequestId
    setCopying(true)
    try {
      const copy = await dispatch(saveLocalCopy(t('designer.conflict.copySuffix'))).unwrap()
      if (ownsDocument()) message.success(t('designer.conflict.copied', { name: copy.name }))
    } catch {
      if (ownsDocument()) message.error(t('designer.save.failed'))
    } finally {
      // The stored copy still belongs to its original document after navigation.
      if (copyRequestId.current === documentRequestId) {
        copyRequestId.current = null
        setCopying(false)
      }
    }
  }
  const reload = () => {
    reloadConfirmation.current?.destroy()
    reloadConfirmation.current = modal.confirm({
      title: t('designer.conflict.reload'),
      content: t('designer.conflict.reloadConfirm'),
      okText: t('designer.conflict.reload'),
      onOk: async () => {
        if (!ownsDocument()) return
        const request = operateBinding
          ? dispatch(loadOperateProcess(operateBinding.processCode))
          : dispatch(loadProcess(currentProcess.id))
        let cancelled = false
        const abort = () => {
          cancelled = true
          // An accepted reload changes the document before its effect cleanup runs.
          const loadedDocumentId = dispatch(
            (_dispatch, getState) => getState().editor.present.documentRequestId
          )
          if (loadedDocumentId !== request.requestId) request.abort()
        }
        abortReload.current = abort
        try {
          await request.unwrap()
        } catch {
          if (!cancelled && mounted.current) message.error(t('designer.conflict.reloadFailed'))
        } finally {
          if (abortReload.current === abort) abortReload.current = null
        }
      },
      onCancel: () => {
        abortReload.current?.()
        abortReload.current = null
      },
    })
  }
  return (
    <Alert
      type="warning"
      showIcon
      title={t('designer.conflict.title')}
      description={t(
        conflict.reason === 'deleted' ? 'designer.conflict.deleted' : 'designer.conflict.changed'
      )}
      action={
        <Space wrap>
          <Button disabled={!canExport} onClick={exportEdits}>
            {t('designer.conflict.export')}
          </Button>
          <Button loading={copying} disabled={editor.isLoading} onClick={() => void copyEdits()}>
            {t('designer.conflict.copy')}
          </Button>
          <Button
            disabled={editor.isLoading || copying || conflict.reason === 'deleted'}
            onClick={reload}
          >
            {t('designer.conflict.reload')}
          </Button>
        </Space>
      }
    />
  )
}
