import { Alert, Button, Modal } from 'antd'
import { useEffect, useId, useState } from 'react'
import { useTranslation } from 'react-i18next'

import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'

import { SuspenseFallback } from './LoadingFeedback'

interface CreateConnectionDialogProps {
  open: boolean
  initialNodeIds: string[]
  process: UnifiedProcessDefinition
  onCancel: () => void
  onCreate: (sourceId: string, targetId: string) => void
}

const loadForm = () => import('./CreateConnectionForm')
type ConnectionForm = Awaited<ReturnType<typeof loadForm>>['default']

// Start on intent. Opening the dialog handles any failure and can retry the request.
export function preloadConnectionForm() {
  void loadForm().catch(() => undefined)
}

export default function CreateConnectionDialog({
  open,
  onCancel,
  ...props
}: CreateConnectionDialogProps) {
  const { t } = useTranslation()
  const formId = useId()
  const [Form, setForm] = useState<ConnectionForm | null>(null)
  const [failed, setFailed] = useState(false)

  useEffect(() => {
    if (!open) {
      setFailed(false)
      return
    }
    if (Form || failed) return
    let active = true
    void loadForm().then(
      (module) => {
        if (active) setForm(() => module.default)
      },
      () => {
        if (active) setFailed(true)
      }
    )
    return () => {
      active = false
    }
  }, [open, Form, failed])

  return (
    <Modal
      open={open}
      destroyOnHidden
      title={t('designer.connection.createTitle')}
      okText={t('designer.connection.create')}
      cancelText={t('common.cancel')}
      onCancel={onCancel}
      okButtonProps={{ disabled: !Form, htmlType: 'submit', form: formId }}
    >
      <p>{t('designer.connection.createHint')}</p>
      {Form ? (
        <Form {...props} open={open} id={formId} />
      ) : failed ? (
        <Alert
          type="error"
          showIcon
          title={t('error.loadFailed')}
          action={<Button onClick={() => setFailed(false)}>{t('common.retry')}</Button>}
        />
      ) : (
        <SuspenseFallback />
      )}
    </Modal>
  )
}
