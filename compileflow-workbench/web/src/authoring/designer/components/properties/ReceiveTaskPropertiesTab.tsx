import { AutoComplete, Form, Input } from 'antd'
import { useState } from 'react'
import { useTranslation } from 'react-i18next'

import { useAppDispatch, useAppSelector } from '@/app/hooks'
import { messageIdIssue } from '@/shared/processes/types/bpmnIdentifiers'
import type { BpmnMessageDefinition } from '@/shared/processes/types/flowDefinition'

import { usePendingFieldDraft } from '../../hooks/usePendingFieldDraft'
import { usePropertyLabels } from '../../hooks/usePropertyLabels'
import { selectCurrentProcess, updateProcessInfo } from '../../store/editorSlice'
import type { BpmnNodePropertyTabProps } from '../../types/propertyTabs'

import { BpmnLoopCharacteristicsFields } from './BpmnLoopCharacteristicsFields'
import { PropertiesTabLayout } from './PropertiesTabLayout'
import { WaitDeadlineFields } from './WaitDeadlineFields'
import { WaitOutputsField } from './WaitOutputsField'
import { WaitTargetField } from './WaitTargetField'

function useMessageReferenceDraft(
  node: BpmnNodePropertyTabProps['node'],
  messages: BpmnMessageDefinition[]
) {
  const documentRequestId = useAppSelector((state) => state.editor.present.documentRequestId)
  const messageRef =
    typeof node.properties.messageRef === 'string' ? node.properties.messageRef : ''
  const [draft, setDraft] = useState<{
    node: typeof node
    documentRequestId: string | null
    text: string
  } | null>(null)
  const ownsDraft = draft?.node === node && draft.documentRequestId === documentRequestId
  const input = ownsDraft ? draft.text : messageRef
  const id = input.trim()
  const messageDefinition = messages.find((message) => message.id === id)
  usePendingFieldDraft(
    documentRequestId,
    ownsDraft && (id !== messageRef || Boolean(id && !messageDefinition))
  )
  return {
    messageRef,
    input,
    messageDefinition,
    updateDraft: (text: string) => setDraft({ node, documentRequestId, text }),
    clearDraft: () => setDraft(null),
  }
}

export default function ReceiveTaskPropertiesTab({ node, onUpdate }: BpmnNodePropertyTabProps) {
  const { t } = useTranslation()
  const labels = usePropertyLabels()
  const dispatch = useAppDispatch()
  const flow = useAppSelector(selectCurrentProcess)
  const messages = flow?.messages || []
  const p = node.properties
  const { messageRef, input, messageDefinition, updateDraft, clearDraft } =
    useMessageReferenceDraft(node, messages)
  const id = input.trim()
  const issue = id && flow?.type === 'BPMN' ? messageIdIssue(flow, id) : undefined
  const eventName = messageDefinition?.name ?? ''

  const update = (field: string, value: unknown) => {
    onUpdate(node.id, { [field]: value })
  }

  const handleMessageRefCommit = (value: string) => {
    clearDraft()
    const ref = value.trim()
    if (ref !== messageRef || (ref && !messages.some((message) => message.id === ref))) {
      update('messageRef', ref)
    }
  }

  const handleEventNameChange = (value: string) => {
    if (issue || !messageDefinition) return
    dispatch(
      updateProcessInfo({
        messages: messages.map((message) =>
          message.id === id ? { ...message, name: value } : message
        ),
      })
    )
  }

  return (
    <PropertiesTabLayout title={t('designer.props.section.messageConfig')}>
      <Form.Item
        label={t('designer.props.node.receiveTask.messageId')}
        required
        validateStatus={issue ? 'error' : undefined}
        help={
          issue
            ? t(`designer.validation.property.${issue}`, { id, messageId: id })
            : t('designer.props.node.receiveTask.messageHelp')
        }
      >
        <AutoComplete
          value={input}
          options={messages.map((message) => ({
            value: message.id,
            label: `${message.id} (${message.name})`,
          }))}
          onChange={updateDraft}
          onSelect={handleMessageRefCommit}
          onBlur={() => handleMessageRefCommit(input)}
          placeholder={labels.phMessageId}
          aria-label={t('designer.props.node.receiveTask.messageId')}
          filterOption={(input, option) =>
            String(option?.label || option?.value || '')
              .toLowerCase()
              .includes(input.toLowerCase())
          }
        />
      </Form.Item>
      <Form.Item
        label={t('designer.props.node.receiveTask.eventName')}
        required
        help={t('designer.props.node.receiveTask.eventNameHelp')}
      >
        <Input
          value={eventName}
          disabled={Boolean(issue) || !messageDefinition}
          onChange={(event) => handleEventNameChange(event.target.value)}
          placeholder={t('designer.props.node.receiveTask.eventNamePlaceholder')}
          aria-label={t('designer.props.node.receiveTask.eventName')}
        />
      </Form.Item>
      <WaitDeadlineFields value={node.properties} onChange={(value) => onUpdate(node.id, value)} />
      <WaitTargetField
        value={p.outcomeVariable}
        onChange={(value) => update('outcomeVariable', value)}
      />
      <WaitTargetField
        property="resolvedAtVariable"
        value={p.resolvedAtVariable}
        onChange={(value) => update('resolvedAtVariable', value)}
      />
      <WaitOutputsField properties={p} onChange={(value) => update('waitOutputs', value)} />
      <p>{t('designer.props.node.waitTask.triggerTip')}</p>
      <BpmnLoopCharacteristicsFields
        value={p.loopCharacteristics}
        onChange={(loopCharacteristics) => update('loopCharacteristics', loopCharacteristics)}
      />
    </PropertiesTabLayout>
  )
}
