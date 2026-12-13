import { Form, Input } from 'antd'
import { useTranslation } from 'react-i18next'

import type { TbbpmNode } from '@/shared/processes/types/tbbpm'

import { usePropertyChange } from '../../hooks/usePropertyChange'

import { InvalidPropertyValue } from './InvalidPropertyValue'
import { PropertiesTabLayout } from './PropertiesTabLayout'

interface NotePropertiesTabProps {
  node: TbbpmNode
  onUpdate: (_nodeId: string, _updates: Partial<TbbpmNode['properties']>) => void
}

export function NotePropertiesTab({ node, onUpdate }: NotePropertiesTabProps) {
  const { t } = useTranslation()
  const { handleInputChange } = usePropertyChange(node.id, onUpdate)
  const comment = node.properties.comment
  const invalidComment = comment !== undefined && typeof comment !== 'string'

  return (
    <PropertiesTabLayout
      title={t('designer.props.node.note.title')}
      description={t('designer.props.node.note.desc')}
    >
      <Form.Item
        label={t('designer.props.node.note.content')}
        validateStatus={invalidComment ? 'error' : undefined}
      >
        {invalidComment ? (
          <InvalidPropertyValue onClear={() => onUpdate(node.id, { comment: undefined })} />
        ) : (
          <Input.TextArea
            aria-label={t('designer.props.node.note.content')}
            value={comment ?? ''}
            onChange={handleInputChange('comment')}
            placeholder={t('designer.props.node.note.contentPlaceholder')}
            rows={4}
          />
        )}
      </Form.Item>
    </PropertiesTabLayout>
  )
}
