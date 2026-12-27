import { DeleteOutlined, PlusOutlined } from '@ant-design/icons'
import type { FormInstance } from 'antd'
import { App, Button, Empty, Form, Input, Popconfirm, Select, Space, Table } from 'antd'
import type { ColumnsType } from 'antd/es/table'
import { useCallback, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'

import { useAppDispatch, useAppSelector } from '@/app/hooks'
import { LocalizedModal as Modal } from '@/shared/components/LocalizedModal'
import { useEscapeToClose } from '@/shared/hooks/useEscapeToClose'
import { useMediaQuery } from '@/shared/hooks/useMediaQuery'
import type { ProcessVariable } from '@/shared/processes/types/flowDefinition'
import {
  isJavaIdentifier,
  isReservedJavaIdentifier,
} from '@/shared/processes/types/javaIdentifiers'

import { selectCurrentProcess, updateProcessInfo } from '../store/editorSlice'

import { DefaultValueEditor } from './properties/DefaultValueEditor'

import './DesignerSurfaces.css'
import './ProcessVariablesDialog.css'

interface ProcessVariablesDialogProps {
  open: boolean
  onClose: () => void
}

interface VariableTableRow extends ProcessVariable {
  _index: number
  key: number
}

interface VariableTableProps {
  rows: VariableTableRow[]
  onDelete: (index: number) => void
  onEdit: (variable: ProcessVariable, index: number) => void
}

interface VariableEditModalProps {
  editingIndex: number
  form: FormInstance<ProcessVariable>
  open: boolean
  onCancel: () => void
  onSave: () => void
}

const DIRECTION_VALUES = [
  'param',
  'return',
  'inner',
] as const satisfies readonly ProcessVariable['inOutType'][]

const decodeVariableTip = (tip: string) => tip.replace(/&lt;/g, '<').replace(/&gt;/g, '>')

function useDirectionLabel() {
  const { t } = useTranslation()

  return useCallback(
    (value: string) => {
      const labels: Record<string, string> = {
        param: t('designer.variableManager.dir.param'),
        return: t('designer.variableManager.dir.return'),
        inner: t('designer.variableManager.dir.inner'),
      }
      return labels[value] || value
    },
    [t]
  )
}

function formatDefaultValue(value: string | undefined) {
  return value === undefined ? '-' : value === '' ? '""' : value
}

function VariableActions({
  row,
  onEdit,
  onDelete,
}: Pick<VariableTableProps, 'onEdit' | 'onDelete'> & { row: VariableTableRow }) {
  const { t } = useTranslation()
  const [deleteTarget, setDeleteTarget] = useState<VariableTableRow | null>(null)
  return (
    <Space>
      <Button
        type="link"
        size="small"
        data-variable-edit-index={row._index}
        onClick={() => onEdit(row, row._index)}
      >
        {t('common.edit')}
      </Button>
      <Popconfirm
        title={t('designer.variableManager.deleteConfirm')}
        description={
          <code
            style={{
              display: 'block',
              maxWidth: 'min(240px, calc(100vw - 100px))',
              overflowWrap: 'anywhere',
            }}
          >
            {row.name}
          </code>
        }
        open={deleteTarget === row}
        onOpenChange={(nextOpen) => setDeleteTarget(nextOpen ? row : null)}
        onConfirm={() => {
          // A reused table position must not confirm deletion of a replacement variable.
          if (deleteTarget !== row) return
          setDeleteTarget(null)
          onDelete(row._index)
        }}
      >
        <Button
          type="link"
          size="small"
          danger
          icon={<DeleteOutlined />}
          aria-label={t('common.delete')}
        />
      </Popconfirm>
    </Space>
  )
}

function VariableTable({ rows, onDelete, onEdit }: VariableTableProps) {
  const { t } = useTranslation()
  const directionLabel = useDirectionLabel()
  const compact = useMediaQuery('(max-width: 767px)')
  const columns = useMemo<ColumnsType<VariableTableRow>>(
    () => [
      {
        title: t('designer.variableManager.col.name'),
        dataIndex: 'name',
        key: 'name',
        width: 120,
      },
      {
        title: t('designer.variableManager.col.dataType'),
        dataIndex: 'type',
        key: 'type',
        ellipsis: true,
      },
      {
        title: t('designer.variableManager.col.direction'),
        dataIndex: 'inOutType',
        key: 'inOutType',
        width: 80,
        render: (value: string) => directionLabel(value),
      },
      {
        title: t('designer.variableManager.col.defaultValue'),
        dataIndex: 'defaultValue',
        key: 'defaultValue',
        ellipsis: true,
        render: formatDefaultValue,
      },
      {
        title: t('designer.variableManager.col.description'),
        dataIndex: 'description',
        key: 'description',
        ellipsis: true,
      },
      {
        title: t('designer.variableManager.col.actions'),
        key: 'actions',
        width: 100,
        render: (_, record) => <VariableActions row={record} onEdit={onEdit} onDelete={onDelete} />,
      },
    ],
    [directionLabel, onDelete, onEdit, t]
  )

  if (compact) {
    if (!rows.length) {
      return (
        <Empty
          image={Empty.PRESENTED_IMAGE_SIMPLE}
          description={t('designer.variableManager.empty')}
        />
      )
    }
    return (
      <ul className="variable-manager-list" aria-label={t('designer.variableManager.title')}>
        {rows.map((row) => (
          <li key={row.key} className="variable-manager-item">
            <div className="variable-manager-item-heading">
              <strong>{row.name}</strong>
              <span className="variable-manager-direction">{directionLabel(row.inOutType)}</span>
            </div>
            <dl className="variable-manager-item-details">
              <dt>{t('designer.variableManager.col.dataType')}</dt>
              <dd>
                <code>{row.type}</code>
              </dd>
              <dt>{t('designer.variableManager.col.defaultValue')}</dt>
              <dd>
                <code>{formatDefaultValue(row.defaultValue)}</code>
              </dd>
              {row.description && (
                <>
                  <dt>{t('designer.variableManager.col.description')}</dt>
                  <dd>{row.description}</dd>
                </>
              )}
            </dl>
            <div className="variable-manager-item-actions">
              <VariableActions row={row} onEdit={onEdit} onDelete={onDelete} />
            </div>
          </li>
        ))}
      </ul>
    )
  }

  return (
    <Table
      columns={columns}
      dataSource={rows}
      size="small"
      pagination={false}
      locale={{ emptyText: t('designer.variableManager.empty') }}
    />
  )
}

function VariableEditModal({ editingIndex, form, open, onCancel, onSave }: VariableEditModalProps) {
  const { t } = useTranslation()
  const defaultValue = Form.useWatch('defaultValue', form)
  const role = Form.useWatch('inOutType', form)
  useEscapeToClose(open, onCancel)

  return (
    <Modal
      title={
        editingIndex >= 0 ? t('designer.variableManager.edit') : t('designer.variableManager.add')
      }
      open={open}
      onOk={onSave}
      onCancel={onCancel}
      okText={t('common.save')}
      cancelText={t('common.cancel')}
      className="designer-surface-modal"
      destroyOnHidden
    >
      <Form form={form} layout="vertical" size="small">
        <Form.Item
          label={t('designer.variableManager.field.name')}
          name="name"
          rules={[
            {
              type: 'string',
              required: true,
              whitespace: true,
              message: t('designer.variableManager.field.nameRequired'),
            },
            {
              validator: async (_, value: unknown) => {
                const name = typeof value === 'string' ? value.trim() : ''
                if (!name) return
                if (!isJavaIdentifier(name)) {
                  throw new Error(t('designer.variableManager.field.nameInvalid'))
                }
                if (isReservedJavaIdentifier(name)) {
                  throw new Error(t('designer.variableManager.field.nameReserved'))
                }
              },
            },
          ]}
        >
          <Input
            aria-label={t('designer.variableManager.field.name')}
            placeholder={t('designer.variableManager.field.namePlaceholder')}
          />
        </Form.Item>
        <Form.Item
          label={t('designer.variableManager.field.dataType')}
          name="type"
          extra={decodeVariableTip(t('designer.variableManager.tip'))}
          rules={[
            {
              type: 'string',
              required: true,
              whitespace: true,
              message: t('designer.variableManager.field.dataTypeRequired'),
            },
          ]}
        >
          <Input
            aria-label={t('designer.variableManager.field.dataType')}
            placeholder={t('designer.variableManager.field.dataTypePlaceholder')}
          />
        </Form.Item>
        <Form.Item
          label={t('designer.variableManager.field.direction')}
          name="inOutType"
          extra={
            DIRECTION_VALUES.includes(role)
              ? t(`designer.variableManager.roleHelp.${role}`)
              : undefined
          }
          rules={[{ required: true }]}
        >
          <Select aria-label={t('designer.variableManager.field.direction')}>
            {DIRECTION_VALUES.map((value) => (
              <Select.Option key={value} value={value}>
                {t(`designer.variableManager.dir.${value}`)} ({value})
              </Select.Option>
            ))}
          </Select>
        </Form.Item>
        <Form.Item label={t('designer.variableManager.field.description')} name="description">
          <Input
            aria-label={t('designer.variableManager.field.description')}
            placeholder={t('designer.variableManager.field.descriptionPlaceholder')}
          />
        </Form.Item>
        <Form.Item name="defaultValue" hidden>
          <Input aria-label={t('designer.variableManager.field.defaultValue')} />
        </Form.Item>
        <Form.Item label={t('designer.variableManager.field.defaultValue')}>
          <DefaultValueEditor
            value={defaultValue}
            onChange={(value) => form.setFieldValue('defaultValue', value)}
            enabledLabel={t('designer.props.common.defaultValueEnabled')}
            placeholder={t('designer.variableManager.field.defaultValuePlaceholder')}
          />
        </Form.Item>
      </Form>
    </Modal>
  )
}

function useVariableDeleteFocus(
  open: boolean,
  documentId: string | null,
  variables: ProcessVariable[] | undefined
) {
  const variableListRef = useRef<HTMLDivElement>(null)
  const pendingDeleteFocus = useRef<{
    documentId: string | null
    variables: ProcessVariable[]
    index: number
  } | null>(null)

  useLayoutEffect(() => {
    const pending = pendingDeleteFocus.current
    pendingDeleteFocus.current = null
    if (!open || !pending || pending.documentId !== documentId || pending.variables !== variables) {
      return
    }
    // Restore focus only after the confirmed deletion is rendered.
    const target =
      variableListRef.current?.querySelector<HTMLButtonElement>(
        `[data-variable-edit-index="${pending.index}"]`
      ) ??
      variableListRef.current?.querySelector<HTMLButtonElement>('.variable-manager-actions button')
    target?.focus()
  }, [documentId, open, variables])

  return { variableListRef, pendingDeleteFocus }
}

function ProcessVariablesDialog({ open, onClose }: ProcessVariablesDialogProps) {
  const { message } = App.useApp()
  const { t } = useTranslation()
  const dispatch = useAppDispatch()
  const currentProcess = useAppSelector(selectCurrentProcess)
  const documentId = useAppSelector((state) => state.editor.present.documentRequestId)
  const [showEditModal, setShowEditModal] = useState(false)
  const [editingIndex, setEditingIndex] = useState<number>(-1)
  const [form] = Form.useForm<ProcessVariable>()
  const editGeneration = useRef(0)
  const { variableListRef, pendingDeleteFocus } = useVariableDeleteFocus(
    open,
    documentId,
    currentProcess?.variables
  )
  const cancelEdit = useCallback(() => {
    editGeneration.current += 1
    setShowEditModal(false)
  }, [])
  useLayoutEffect(() => {
    // Undo or row replacement can change which variable an editing index identifies.
    cancelEdit()
    return () => {
      editGeneration.current += 1
    }
  }, [documentId, open, currentProcess?.variables, cancelEdit])

  useEscapeToClose(open && !showEditModal, onClose)
  const vars = currentProcess?.variables ?? []
  const rows = useMemo(
    () => vars.map((variable, index) => ({ ...variable, _index: index, key: index })),
    [vars]
  )

  const saveVars = useCallback(
    (newVars: ProcessVariable[]) => {
      return dispatch((currentDispatch, getState) => {
        const editor = getState().editor.present
        if (
          editor.documentRequestId !== documentId ||
          editor.isLoading ||
          editor.currentProcess?.variables !== currentProcess?.variables
        )
          return false
        currentDispatch(updateProcessInfo({ variables: newVars }))
        return true
      })
    },
    [dispatch, documentId, currentProcess?.variables]
  )

  const handleAdd = useCallback(() => {
    editGeneration.current += 1
    setEditingIndex(-1)
    form.resetFields()
    form.setFieldsValue({ inOutType: 'param' })
    setShowEditModal(true)
  }, [form])

  const handleEdit = useCallback(
    (variable: ProcessVariable, index: number) => {
      editGeneration.current += 1
      setEditingIndex(index)
      form.resetFields()
      form.setFieldsValue(variable)
      setShowEditModal(true)
    },
    [form]
  )

  const handleDelete = useCallback(
    (index: number) => {
      const variables = vars.filter((_, itemIndex) => itemIndex !== index)
      pendingDeleteFocus.current = {
        documentId,
        variables,
        index: Math.min(index, variables.length - 1),
      }
      if (!saveVars(variables)) {
        pendingDeleteFocus.current = null
        return
      }
      message.success(t('designer.variableManager.deleted'))
    },
    [documentId, message, pendingDeleteFocus, saveVars, t, vars]
  )

  const handleSave = useCallback(async () => {
    const generation = ++editGeneration.current
    try {
      const values = await form.validateFields()
      if (generation !== editGeneration.current) return
      const normalizedValues = {
        ...values,
        name: values.name.trim(),
        type: values.type.trim(),
      }
      const duplicateName = vars.some(
        (variable, index) => index !== editingIndex && variable.name === normalizedValues.name
      )
      if (duplicateName) {
        form.setFields([
          {
            name: 'name',
            errors: [t('designer.variableManager.field.nameDuplicate')],
          },
        ])
        return
      }
      const newVars =
        editingIndex >= 0
          ? vars.map((variable, index) => (index === editingIndex ? normalizedValues : variable))
          : [...vars, normalizedValues]

      if (!saveVars(newVars)) return
      setShowEditModal(false)
      message.success(
        editingIndex >= 0
          ? t('designer.variableManager.updated')
          : t('designer.variableManager.added')
      )
    } catch {
      return
    }
  }, [editingIndex, form, saveVars, t, vars])

  return (
    <>
      <Modal
        title={t('designer.variableManager.title')}
        open={open}
        onCancel={onClose}
        footer={null}
        width={880}
        className="designer-surface-modal"
        destroyOnHidden
      >
        <div ref={variableListRef}>
          <div className="variable-manager-actions">
            <Button type="primary" icon={<PlusOutlined />} onClick={handleAdd}>
              {t('designer.variableManager.add')}
            </Button>
          </div>
          <VariableTable key={documentId} rows={rows} onDelete={handleDelete} onEdit={handleEdit} />
        </div>
      </Modal>

      <VariableEditModal
        editingIndex={editingIndex}
        form={form}
        open={showEditModal}
        onCancel={cancelEdit}
        onSave={() => void handleSave()}
      />
    </>
  )
}

export default ProcessVariablesDialog
