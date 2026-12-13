import {
  ArrowLeftOutlined,
  BugOutlined,
  CheckOutlined,
  CheckSquareOutlined,
  CodeOutlined,
  CopyOutlined,
  DeleteOutlined,
  DownloadOutlined,
  EditOutlined,
  ExportOutlined,
  HistoryOutlined,
  KeyOutlined,
  MoreOutlined,
  QuestionCircleOutlined,
  RedoOutlined,
  SaveOutlined,
  SearchOutlined,
  SettingOutlined,
  SnippetsOutlined,
  UndoOutlined,
  UploadOutlined,
} from '@ant-design/icons'
import type { MenuProps } from 'antd'
import { App, Button, Dropdown, Input, Space, Tag, Tooltip } from 'antd'
import type { TFunction } from 'i18next'
import { memo, useCallback, useLayoutEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'

import { LocalizedModal } from '@/shared/components/LocalizedModal'
import { useMediaQuery } from '@/shared/hooks/useMediaQuery'
import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'

interface DesignerHeaderProps {
  currentProcess: UnifiedProcessDefinition
  isModified: boolean
  isSaving: boolean
  canUndo: boolean
  canRedo: boolean
  onBack: () => void
  onSave: () => void
  onUndo: () => void
  onRedo: () => void
  onCopy?: () => void
  onPaste?: () => void
  onUpdateName: (name: string) => void
  onNameDraftChange?: (pending: boolean) => void
  onExportXml?: () => void
  onImportXml?: () => void
  onExportImage?: () => void
  onDuplicate?: () => void
  onDelete?: () => void
  onValidate?: () => void
  onDebug?: () => void
  onToggleGrid?: () => void
  showGridlines: boolean
  onSearch?: () => void
  onShowShortcuts?: () => void
  onShowVariables?: () => void
  onShowHelp?: () => void
  onShowXmlEditor?: () => void
  onShowLocalSnapshots?: () => void
  /** Shown when the flow is opened from the operate console (business key). */
  operateProcessCode?: string | null
}

type HeaderActionDefinition = (() => void) | undefined

interface ProcessNameEditorProps {
  currentProcess: UnifiedProcessDefinition
  isModified: boolean
  onUpdateName: (name: string) => void
  onNameDraftChange?: (pending: boolean) => void
}

interface ToolButtonProps {
  ariaLabel: string
  disabled?: boolean
  icon: React.ReactNode
  label?: string
  onClick?: HeaderActionDefinition
  pressed?: boolean
  title: string
}

interface HeaderLeftProps {
  currentProcess: UnifiedProcessDefinition
  isModified: boolean
  onBack: () => void
  onUpdateName: (name: string) => void
  onNameDraftChange?: (pending: boolean) => void
  operateProcessCode?: string | null
}

interface SaveButtonProps {
  isModified: boolean
  isSaving: boolean
  onSave: () => void
}

interface MoreMenuOptions {
  confirmDelete: () => void
  onDuplicate?: () => void
  onExportImage?: () => void
  onExportXml?: () => void
  onImportXml?: () => void
  onShowXmlEditor?: () => void
  operateProcessCode?: string | null
  t: TFunction
}

interface CompactMenuOptions extends MoreMenuOptions {
  canRedo: boolean
  canUndo: boolean
  showGridlines: boolean
  onCopy?: () => void
  onDebug?: () => void
  onPaste?: () => void
  onRedo: () => void
  onSearch?: () => void
  onShowHelp?: () => void
  onShowShortcuts?: () => void
  onShowVariables?: () => void
  onShowLocalSnapshots?: () => void
  onToggleGrid?: () => void
  onUndo: () => void
  onValidate?: () => void
}

const HeaderToolButton = ({
  ariaLabel,
  disabled,
  icon,
  label,
  onClick,
  pressed,
  title,
}: ToolButtonProps) => (
  <Tooltip title={title}>
    <Button
      type="text"
      size="small"
      icon={icon}
      onClick={onClick}
      disabled={disabled}
      aria-label={ariaLabel}
      aria-pressed={pressed}
      className={label ? 'header-labeled-tool' : undefined}
    >
      {label && <span className="header-tool-label">{label}</span>}
    </Button>
  </Tooltip>
)

type HeaderCommand = {
  key: string
  label: string
  icon: React.ReactNode
  onClick?: HeaderActionDefinition
  disabled?: boolean
  pressed?: boolean
  danger?: boolean
}

interface HeaderCommandGroup {
  key: string
  label: string
  children: HeaderCommand[]
}

function buildFileCommands({
  confirmDelete,
  onDuplicate,
  onExportImage,
  onExportXml,
  onImportXml,
  onShowXmlEditor,
  operateProcessCode,
  t,
}: MoreMenuOptions): HeaderCommandGroup[] {
  const flowChildren: HeaderCommand[] = []

  if (!operateProcessCode) {
    flowChildren.push({
      key: 'duplicate',
      label: t('designer.header.menu.duplicate'),
      icon: <CopyOutlined />,
      onClick: onDuplicate,
    })
  }

  flowChildren.push({
    key: 'delete',
    label: t('designer.header.menu.deleteProcess'),
    icon: <DeleteOutlined />,
    danger: true,
    onClick: confirmDelete,
  })

  return [
    {
      key: 'export',
      label: t('designer.header.menu.exportGroup'),
      children: [
        {
          key: 'export-xml',
          label: t('designer.header.menu.exportXml'),
          icon: <DownloadOutlined />,
          onClick: onExportXml,
        },
        {
          key: 'export-image',
          label: t('designer.header.menu.exportImage'),
          icon: <ExportOutlined />,
          onClick: onExportImage,
        },
        {
          key: 'import-xml',
          label: t('designer.header.menu.importXml'),
          icon: <UploadOutlined />,
          onClick: onImportXml,
        },
        {
          key: 'xml-editor',
          label: t('designer.header.menu.xmlEditor'),
          icon: <CodeOutlined />,
          onClick: onShowXmlEditor,
        },
      ],
    },
    {
      key: 'flow',
      label: t('designer.header.menu.flowGroup'),
      children: flowChildren,
    },
  ]
}

function buildMoreActions(options: MoreMenuOptions): NonNullable<MenuProps['items']> {
  const [files, flow] = buildFileCommands(options)
  return [{ ...files, type: 'group' }, { type: 'divider' }, { ...flow, type: 'group' }]
}

function GridIcon() {
  return (
    <svg width="1em" height="1em" viewBox="0 0 16 16" aria-hidden="true">
      <path
        d="M2 2h.1M8 2h.1M14 2h.1M2 8h.1M8 8h.1M14 8h.1M2 14h.1M8 14h.1M14 14h.1"
        stroke="currentColor"
        strokeLinecap="round"
        strokeWidth="2.4"
      />
    </svg>
  )
}

function buildCompactActions(options: CompactMenuOptions): HeaderCommandGroup[] {
  const toolItems: HeaderCommand[] = [
    {
      key: 'toggle-grid',
      label: options.t('designer.header.toggleGrid'),
      icon: <GridIcon />,
      onClick: options.onToggleGrid,
      pressed: options.showGridlines,
    },
    {
      key: 'search',
      label: options.t('designer.header.searchNodes'),
      icon: <SearchOutlined />,
      onClick: options.onSearch,
    },
    {
      key: 'validate',
      label: options.t('designer.header.validate'),
      icon: <CheckSquareOutlined />,
      onClick: options.onValidate,
    },
    {
      key: 'debug',
      label: options.t('designer.header.debug'),
      icon: <BugOutlined />,
      onClick: options.onDebug,
    },
  ]

  toolItems.push(...buildInfoActions(options, options.t))

  return [
    {
      key: 'editing',
      label: options.t('designer.header.menu.editingGroup'),
      children: [
        {
          key: 'undo',
          label: options.t('designer.header.undo'),
          icon: <UndoOutlined />,
          disabled: !options.canUndo,
          onClick: options.onUndo,
        },
        {
          key: 'redo',
          label: options.t('designer.header.redo'),
          icon: <RedoOutlined />,
          disabled: !options.canRedo,
          onClick: options.onRedo,
        },
        {
          key: 'copy',
          label: options.t('designer.header.copy'),
          icon: <CopyOutlined />,
          disabled: !options.onCopy,
          onClick: options.onCopy,
        },
        {
          key: 'paste',
          label: options.t('designer.header.paste'),
          icon: <SnippetsOutlined />,
          disabled: !options.onPaste,
          onClick: options.onPaste,
        },
      ],
    },
    {
      key: 'tools',
      label: options.t('designer.header.menu.toolsGroup'),
      children: toolItems,
    },
    ...buildFileCommands(options),
  ]
}

function ProcessNameEditor({
  currentProcess,
  isModified,
  onUpdateName,
  onNameDraftChange,
}: ProcessNameEditorProps) {
  const { t } = useTranslation()
  const [isEditingName, setIsEditingName] = useState(false)
  const [tempName, setTempName] = useState('')
  const pendingName =
    isEditingName && Boolean(tempName.trim()) && tempName.trim() !== currentProcess.name
  useLayoutEffect(() => {
    onNameDraftChange?.(pendingName)
    return () => onNameDraftChange?.(false)
  }, [onNameDraftChange, pendingName])

  const startEditingName = useCallback(() => {
    setTempName(currentProcess.name)
    setIsEditingName(true)
  }, [currentProcess.name])

  const handleNameSave = useCallback(() => {
    if (tempName.trim()) {
      onUpdateName(tempName.trim())
    }
    setIsEditingName(false)
  }, [onUpdateName, tempName])

  return (
    <>
      <h1 className="designer-sr-only">{currentProcess.name}</h1>
      <Tooltip title={isEditingName ? undefined : t('designer.header.editName')} placement="bottom">
        <div className="flow-name-editor">
          {isEditingName ? (
            <Input.Search
              value={tempName}
              onChange={(event) => setTempName(event.target.value)}
              onSearch={handleNameSave}
              onBlur={handleNameSave}
              onFocus={(event) => event.target.select()}
              onKeyDown={(event) => event.key === 'Escape' && setIsEditingName(false)}
              enterButton={<CheckOutlined aria-label={t('common.save')} />}
              aria-label={t('designer.header.editName')}
              size="small"
              style={{ width: 240 }}
              autoFocus
            />
          ) : (
            <button
              type="button"
              className="flow-name-display"
              onClick={startEditingName}
              aria-label={t('designer.header.editName')}
            >
              <span className="flow-name-text">{currentProcess.name}</span>
              <EditOutlined aria-hidden="true" className="edit-icon" />
              {isModified && (
                <span className="modified-indicator" title={t('designer.header.unsavedChanges')}>
                  ●
                </span>
              )}
            </button>
          )}
        </div>
      </Tooltip>
    </>
  )
}

function ProcessIdentityTags({
  currentProcess,
  operateProcessCode,
}: Pick<HeaderLeftProps, 'currentProcess' | 'operateProcessCode'>) {
  const { t } = useTranslation()
  return (
    <Space size={4} className="header-type-tags">
      <Tag color={currentProcess.type === 'BPMN' ? 'blue' : 'purple'} className="header-type-tag">
        {currentProcess.type}
      </Tag>
      {operateProcessCode && (
        <Tag className="header-type-tag header-process-code-tag" title={operateProcessCode}>
          {operateProcessCode}
        </Tag>
      )}
      <Tag className="header-type-tag">
        {t(operateProcessCode ? 'designer.status.draft' : 'designer.status.local')}
      </Tag>
    </Space>
  )
}

function HeaderLeft({
  currentProcess,
  isModified,
  onBack,
  onUpdateName,
  onNameDraftChange,
  operateProcessCode,
}: HeaderLeftProps) {
  const { t } = useTranslation()
  const backTitle = operateProcessCode
    ? t('designer.header.backToOperate')
    : t('designer.header.backToWorkspace')

  return (
    <div className="header-left">
      <Tooltip title={backTitle}>
        <Button
          type="text"
          size="small"
          icon={<ArrowLeftOutlined />}
          onClick={onBack}
          className="back-button"
          aria-label={backTitle}
        >
          <span className="back-label">
            {operateProcessCode ? t('designer.header.operate') : t('designer.header.workspace')}
          </span>
        </Button>
      </Tooltip>

      <div className="tool-group-divider" />
      <ProcessNameEditor
        currentProcess={currentProcess}
        isModified={isModified}
        onUpdateName={onUpdateName}
        onNameDraftChange={onNameDraftChange}
      />
      <ProcessIdentityTags
        currentProcess={currentProcess}
        operateProcessCode={operateProcessCode}
      />
    </div>
  )
}

function HistoryControls({
  canRedo,
  canUndo,
  onRedo,
  onUndo,
}: Pick<DesignerHeaderProps, 'canRedo' | 'canUndo' | 'onRedo' | 'onUndo'>) {
  const { t } = useTranslation()
  return (
    <div className="toolbar-strip">
      <HeaderToolButton
        title={t('designer.header.undo')}
        ariaLabel={t('designer.header.undo')}
        icon={<UndoOutlined />}
        disabled={!canUndo}
        onClick={onUndo}
      />
      <HeaderToolButton
        title={t('designer.header.redo')}
        ariaLabel={t('designer.header.redo')}
        icon={<RedoOutlined />}
        disabled={!canRedo}
        onClick={onRedo}
      />
    </div>
  )
}

function ClipboardControls({ onCopy, onPaste }: Pick<DesignerHeaderProps, 'onCopy' | 'onPaste'>) {
  const { t } = useTranslation()
  return (
    <div className="toolbar-strip">
      <HeaderToolButton
        title={t('designer.header.copy')}
        ariaLabel={t('designer.header.copy')}
        icon={<CopyOutlined />}
        disabled={!onCopy}
        onClick={onCopy}
      />
      <HeaderToolButton
        title={t('designer.header.paste')}
        ariaLabel={t('designer.header.paste')}
        icon={<SnippetsOutlined />}
        disabled={!onPaste}
        onClick={onPaste}
      />
    </div>
  )
}

function ViewToolControls({
  onDebug,
  onSearch,
  onToggleGrid,
  onValidate,
  showGridlines,
}: Pick<
  DesignerHeaderProps,
  'onDebug' | 'onSearch' | 'onToggleGrid' | 'onValidate' | 'showGridlines'
>) {
  const { t } = useTranslation()
  return (
    <>
      <div className="toolbar-strip">
        <HeaderToolButton
          title={t('designer.header.toggleGrid')}
          ariaLabel={t('designer.header.toggleGrid')}
          icon={<GridIcon />}
          onClick={onToggleGrid}
          pressed={showGridlines}
        />
        <HeaderToolButton
          title={t('designer.header.searchNodes')}
          ariaLabel={t('designer.header.searchNodes')}
          icon={<SearchOutlined />}
          onClick={onSearch}
        />
      </div>
      <HeaderDivider />
      <div className="toolbar-strip primary-tools">
        <HeaderToolButton
          title={t('designer.header.validate')}
          ariaLabel={t('designer.header.validate')}
          label={t('designer.layout.tabValidation')}
          icon={<CheckSquareOutlined />}
          onClick={onValidate}
        />
        <HeaderToolButton
          title={t('designer.header.debug')}
          ariaLabel={t('designer.header.debug')}
          label={t('designer.layout.tabDebug')}
          icon={<BugOutlined />}
          onClick={onDebug}
        />
      </div>
    </>
  )
}

type InfoActions = Pick<
  DesignerHeaderProps,
  | 'onShowHelp'
  | 'onShowShortcuts'
  | 'onShowVariables'
  | 'onShowLocalSnapshots'
  | 'operateProcessCode'
>

/** Desktop and compact menus share the same availability and callbacks. */
function buildInfoActions(options: InfoActions, t: TFunction) {
  const actions = [
    {
      key: 'variables',
      label: t('designer.header.variables'),
      icon: <SettingOutlined />,
      onClick: options.onShowVariables,
    },
    {
      key: 'shortcuts',
      label: t('designer.header.shortcuts'),
      icon: <KeyOutlined />,
      onClick: options.onShowShortcuts,
    },
    {
      key: 'help',
      label: t('designer.header.help'),
      icon: <QuestionCircleOutlined />,
      onClick: options.onShowHelp,
    },
  ]
  if (!options.operateProcessCode && options.onShowLocalSnapshots) {
    actions.push({
      key: 'version-history',
      label: t('designer.localSnapshots.title'),
      icon: <HistoryOutlined />,
      onClick: options.onShowLocalSnapshots,
    })
  }
  return actions
}

function InfoControls(props: InfoActions) {
  const { t } = useTranslation()
  return (
    <div className="toolbar-strip">
      {buildInfoActions(props, t).map((action) => (
        <HeaderToolButton
          key={action.key}
          title={action.label}
          ariaLabel={action.label}
          icon={action.icon}
          onClick={action.onClick}
        />
      ))}
    </div>
  )
}

function SaveButton({ isModified, isSaving, onSave }: SaveButtonProps) {
  const { t } = useTranslation()
  const label = isSaving
    ? t('designer.header.saving')
    : isModified
      ? t('designer.header.saveDirty')
      : t('designer.header.saved')

  return (
    <Button
      type={isModified || isSaving ? 'primary' : 'default'}
      size="small"
      icon={isModified || isSaving ? <SaveOutlined /> : <CheckOutlined />}
      loading={isSaving}
      onClick={onSave}
      className={`header-save-btn${isModified && !isSaving ? ' save-btn-modified' : ''}`}
      aria-label={label}
    >
      {label}
    </Button>
  )
}

function HeaderDivider() {
  return <div className="tool-group-divider" />
}

/** Compact commands are a bounded, touch-friendly surface, never hover submenus. */
function CompactActionsButton({ groups }: { groups: HeaderCommandGroup[] }) {
  const { t } = useTranslation()
  const [open, setOpen] = useState(false)
  const trigger = useRef<HTMLButtonElement | HTMLAnchorElement>(null)
  const restoreFocus = useRef(true)
  const close = () => {
    restoreFocus.current = true
    setOpen(false)
  }

  return (
    <>
      <Button
        ref={trigger}
        type="text"
        size="small"
        icon={<MoreOutlined />}
        className="header-more-btn"
        aria-label={t('designer.header.menu.moreActions')}
        aria-haspopup="dialog"
        aria-expanded={open}
        onClick={() => setOpen(true)}
      />
      <LocalizedModal
        title={t('designer.header.menu.moreActions')}
        open={open}
        centered
        width={560}
        footer={null}
        className="designer-command-modal"
        destroyOnHidden
        focusable={{ focusTriggerAfterClose: false }}
        onCancel={close}
        afterClose={() => {
          // Do not steal focus from an editor or dialog opened by a command.
          if (restoreFocus.current || document.activeElement === document.body) {
            trigger.current?.focus()
          }
        }}
      >
        <div className="designer-command-groups">
          {groups.map((group) => (
            <section key={group.key} className="designer-command-group" aria-label={group.label}>
              <h3>{group.label}</h3>
              <div className="designer-command-grid">
                {group.children.map((action) => (
                  <Button
                    key={action.key}
                    type="text"
                    icon={action.icon}
                    aria-label={action.label}
                    aria-pressed={action.pressed}
                    danger={action.danger}
                    disabled={action.disabled || !action.onClick}
                    onClick={() => {
                      restoreFocus.current = false
                      setOpen(false)
                      action.onClick?.()
                    }}
                  >
                    {action.label}
                  </Button>
                ))}
              </div>
            </section>
          ))}
        </div>
      </LocalizedModal>
    </>
  )
}

function HeaderRight({
  confirmDelete,
  props,
}: {
  confirmDelete: () => void
  props: DesignerHeaderProps
}) {
  const { t } = useTranslation()
  const compact = useMediaQuery('(max-width: 768px)')
  const moreActions = buildMoreActions({
    confirmDelete,
    onDuplicate: props.onDuplicate,
    onExportImage: props.onExportImage,
    onExportXml: props.onExportXml,
    onImportXml: props.onImportXml,
    onShowXmlEditor: props.onShowXmlEditor,
    operateProcessCode: props.operateProcessCode,
    t,
  })
  const compactActions = buildCompactActions({
    canRedo: props.canRedo,
    canUndo: props.canUndo,
    showGridlines: props.showGridlines,
    confirmDelete,
    onCopy: props.onCopy,
    onDebug: props.onDebug,
    onDuplicate: props.onDuplicate,
    onExportImage: props.onExportImage,
    onExportXml: props.onExportXml,
    onImportXml: props.onImportXml,
    onPaste: props.onPaste,
    onRedo: props.onRedo,
    onSearch: props.onSearch,
    onShowHelp: props.onShowHelp,
    onShowShortcuts: props.onShowShortcuts,
    onShowVariables: props.onShowVariables,
    onShowLocalSnapshots: props.onShowLocalSnapshots,
    onShowXmlEditor: props.onShowXmlEditor,
    onToggleGrid: props.onToggleGrid,
    onUndo: props.onUndo,
    onValidate: props.onValidate,
    operateProcessCode: props.operateProcessCode,
    t,
  })

  return (
    <div className="header-right">
      {!compact && (
        <>
          <HistoryControls
            canUndo={props.canUndo}
            canRedo={props.canRedo}
            onUndo={props.onUndo}
            onRedo={props.onRedo}
          />
          <ClipboardControls onCopy={props.onCopy} onPaste={props.onPaste} />
          <HeaderDivider />
          <InfoControls
            onShowVariables={props.onShowVariables}
            onShowShortcuts={props.onShowShortcuts}
            onShowHelp={props.onShowHelp}
            onShowLocalSnapshots={props.onShowLocalSnapshots}
            operateProcessCode={props.operateProcessCode}
          />
          <HeaderDivider />
          <ViewToolControls
            onToggleGrid={props.onToggleGrid}
            onSearch={props.onSearch}
            onValidate={props.onValidate}
            onDebug={props.onDebug}
            showGridlines={props.showGridlines}
          />
        </>
      )}
      <SaveButton isModified={props.isModified} isSaving={props.isSaving} onSave={props.onSave} />
      {compact ? (
        <CompactActionsButton groups={compactActions} />
      ) : (
        // Keep commands stationary between pointer down and up, even during a large import.
        <Dropdown
          menu={{ items: moreActions }}
          trigger={['click']}
          placement="bottomRight"
          transitionName=""
        >
          <Button
            type="text"
            size="small"
            icon={<MoreOutlined />}
            className="header-more-btn"
            aria-label={t('designer.header.menu.moreActions')}
          />
        </Dropdown>
      )}
    </div>
  )
}

const DesignerHeader = memo(function DesignerHeader(props: DesignerHeaderProps) {
  const { modal } = App.useApp()
  const { t } = useTranslation()
  const confirmDelete = useCallback(() => {
    modal.confirm({
      title: t('designer.header.deleteConfirmTitle'),
      content: t(
        props.operateProcessCode
          ? 'designer.header.deleteManagedDraftConfirmContent'
          : 'designer.header.deleteConfirmContent',
        { name: props.currentProcess.name }
      ),
      okText: t('common.delete'),
      okType: 'danger',
      cancelText: t('common.cancel'),
      onOk: props.onDelete,
    })
  }, [modal, props.currentProcess.name, props.onDelete, props.operateProcessCode, t])

  return (
    <div className="designer-header">
      <HeaderLeft
        currentProcess={props.currentProcess}
        isModified={props.isModified}
        onBack={props.onBack}
        onUpdateName={props.onUpdateName}
        onNameDraftChange={props.onNameDraftChange}
        operateProcessCode={props.operateProcessCode}
      />
      <HeaderRight confirmDelete={confirmDelete} props={props} />
    </div>
  )
})

export default DesignerHeader
