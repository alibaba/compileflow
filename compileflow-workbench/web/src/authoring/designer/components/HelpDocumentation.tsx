import { Collapse } from 'antd'
import { useMemo } from 'react'
import { useTranslation } from 'react-i18next'

import { LocalizedModal as Modal } from '@/shared/components/LocalizedModal'
import { useEscapeToClose } from '@/shared/hooks/useEscapeToClose'

import { buildHelpCollapseItems } from './helpDocumentationSections'

import './DesignerSurfaces.css'
import './HelpDocumentation.css'

interface HelpDocumentationProps {
  open: boolean
  onClose: () => void
}

function HelpDocumentation({ open, onClose }: HelpDocumentationProps) {
  const { t, i18n } = useTranslation()
  const docsLanguage = i18n.resolvedLanguage?.startsWith('zh') ? 'zh' : 'en'
  const items = useMemo(() => buildHelpCollapseItems(t, docsLanguage), [t, docsLanguage])
  useEscapeToClose(open, onClose)

  return (
    <Modal
      title={t('designer.help.title')}
      open={open}
      onCancel={onClose}
      footer={null}
      width={800}
      className="designer-surface-modal"
      destroyOnHidden
      style={{ top: 20 }}
    >
      <div className="help-documentation-content">
        <Collapse
          defaultActiveKey={['quick-start']}
          expandIconPosition="end"
          size="large"
          items={items}
        />
      </div>
    </Modal>
  )
}

export default HelpDocumentation
