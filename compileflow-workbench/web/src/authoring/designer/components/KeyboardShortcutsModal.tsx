import { SearchOutlined } from '@ant-design/icons'
import { Empty, Input, Select, Space, Table, Tag } from 'antd'
import type { ColumnsType } from 'antd/es/table'
import { useMemo, useState } from 'react'
import { useTranslation } from 'react-i18next'

import { LocalizedModal as Modal } from '@/shared/components/LocalizedModal'
import { useEscapeToClose } from '@/shared/hooks/useEscapeToClose'
import { useMediaQuery } from '@/shared/hooks/useMediaQuery'

import {
  buildShortcutItems,
  getCategoryColor,
  getCategoryLabel,
  SHORTCUT_CATEGORIES,
  type ShortcutCategory,
  type ShortcutItem,
} from './keyboardShortcutsData'

import './DesignerSurfaces.css'
import './KeyboardShortcutsModal.css'

interface KeyboardShortcutsModalProps {
  open: boolean
  onClose: () => void
}

function ShortcutKeys({ shortcut }: { shortcut: string }) {
  return (
    <Space size={4} wrap>
      {shortcut.split(' / ').map((key) => (
        <kbd key={key} className="kbd-shortcut">
          {key}
        </kbd>
      ))}
    </Space>
  )
}

function KeyboardShortcutsModal({ open, onClose }: KeyboardShortcutsModalProps) {
  const { t } = useTranslation()
  const [searchText, setSearchText] = useState('')
  const [categories, setCategories] = useState<ShortcutCategory[]>([])
  const compact = useMediaQuery('(max-width: 575px)')
  useEscapeToClose(open, onClose)

  const shortcuts = useMemo(() => buildShortcutItems(t), [t])

  const filteredShortcuts = useMemo(() => {
    const lowerSearch = searchText.toLowerCase()
    return shortcuts.filter((item) => {
      if (categories.length > 0 && !categories.includes(item.category)) return false
      const categoryLabel = getCategoryLabel(t, item.category).toLowerCase()
      const description = t(item.descriptionKey).toLowerCase()
      return (
        item.shortcut.toLowerCase().includes(lowerSearch) ||
        description.includes(lowerSearch) ||
        categoryLabel.includes(lowerSearch)
      )
    })
  }, [categories, searchText, shortcuts, t])

  const categoryOptions = useMemo(
    () =>
      SHORTCUT_CATEGORIES.map((category) => ({
        label: getCategoryLabel(t, category),
        value: category,
      })),
    [t]
  )

  const columns: ColumnsType<ShortcutItem> = useMemo(
    () => [
      {
        title: t('designer.shortcutsModal.col.category'),
        dataIndex: 'category',
        key: 'category',
        width: 120,
        render: (category: ShortcutCategory) => (
          <Tag color={getCategoryColor(category)}>{getCategoryLabel(t, category)}</Tag>
        ),
      },
      {
        title: t('designer.shortcutsModal.col.shortcut'),
        dataIndex: 'shortcut',
        key: 'shortcut',
        width: 220,
        render: (shortcut: string) => <ShortcutKeys shortcut={shortcut} />,
      },
      {
        title: t('designer.shortcutsModal.col.description'),
        dataIndex: 'descriptionKey',
        key: 'description',
        render: (descriptionKey: string) => t(descriptionKey),
      },
    ],
    [t]
  )

  return (
    <Modal
      title={t('designer.shortcutsModal.title')}
      open={open}
      onCancel={onClose}
      footer={null}
      width={800}
      className="designer-surface-modal"
      destroyOnHidden
    >
      <Space vertical size="middle" style={{ width: '100%' }}>
        <div className="shortcuts-filters">
          <Input
            placeholder={t('designer.shortcutsModal.searchPlaceholder')}
            aria-label={t('designer.shortcutsModal.searchPlaceholder')}
            prefix={<SearchOutlined aria-hidden="true" />}
            value={searchText}
            onChange={(e) => setSearchText(e.target.value)}
            allowClear
          />
          <Select
            mode="multiple"
            aria-label={t('designer.shortcutsModal.col.category')}
            placeholder={t('designer.shortcutsModal.col.category')}
            value={categories}
            options={categoryOptions}
            onChange={setCategories}
            allowClear
            style={{ width: '100%' }}
          />
        </div>

        {compact ? (
          <>
            {filteredShortcuts.length > 0 ? (
              <ul className="shortcuts-list" aria-label={t('designer.shortcutsModal.title')}>
                {filteredShortcuts.map((item) => (
                  <li key={item.key}>
                    <div className="shortcuts-item-heading">
                      <Tag color={getCategoryColor(item.category)}>
                        {getCategoryLabel(t, item.category)}
                      </Tag>
                      <ShortcutKeys shortcut={item.shortcut} />
                    </div>
                    <p className="shortcuts-item-description">{t(item.descriptionKey)}</p>
                  </li>
                ))}
              </ul>
            ) : (
              <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} />
            )}
          </>
        ) : (
          <Table
            dataSource={filteredShortcuts}
            columns={columns}
            rowKey="key"
            size="small"
            pagination={false}
            scroll={{ y: 500 }}
            bordered
          />
        )}

        <div className="shortcuts-tip">
          <p className="shortcuts-tip-title">{t('designer.shortcutsModal.tipTitle')}</p>
          <ul style={{ marginLeft: 20, marginBottom: 0 }}>
            <li>{t('designer.shortcutsModal.tipMac')}</li>
            <li>{t('designer.shortcutsModal.tipConflict')}</li>
            <li>{t('designer.shortcutsModal.tipHelp')}</li>
          </ul>
        </div>
      </Space>
    </Modal>
  )
}

export default KeyboardShortcutsModal
