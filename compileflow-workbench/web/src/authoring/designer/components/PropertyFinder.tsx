import { SearchOutlined } from '@ant-design/icons'
import { Button, Select } from 'antd'
import { useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'

interface Field {
  label: string
  control: HTMLElement
  row: HTMLElement
}

// Read only the mounted tab's labels when the finder opens. This keeps conditional
// fields and repeated mappings accurate, without indexing user-entered code or values.
function readFields(panel: HTMLElement): Field[] {
  const controls = panel.querySelectorAll<HTMLElement>(
    '.ant-form-item, .routing-branch, .wait-output-field'
  )
  const fields: Field[] = []
  for (const row of controls) {
    if (!row.getClientRects().length) continue
    const control =
      row.querySelector<HTMLElement>(
        'input:not([disabled]),textarea:not([disabled]),[role="switch"],.monaco-editor [tabindex="0"]'
      ) ?? row.querySelector<HTMLElement>('button:not([disabled])')
    if (!control) continue
    const name =
      row.querySelector('.ant-form-item-label label')?.textContent?.trim() ||
      control.getAttribute('aria-label')
    if (!name) continue
    const group = row.closest('.action-mapping-card')?.getAttribute('aria-label')
    fields.push({ label: group ? name + ' · ' + group : name, control, row })
  }
  return fields
}

export function PropertyFinder() {
  const { t } = useTranslation()
  const [fields, setFields] = useState<Field[]>()
  const button = useRef<HTMLButtonElement>(null)
  const jump = (index: number) => {
    const field = fields?.[index]
    setFields(undefined)
    if (!field?.row.isConnected) return
    field.row.scrollIntoView({ block: 'center', inline: 'nearest' })
    field.control.focus({ preventScroll: true })
    if (!window.matchMedia('(prefers-reduced-motion: reduce)').matches) {
      field.row.animate(
        [{ backgroundColor: 'var(--bg-selected)' }, { backgroundColor: 'transparent' }],
        { duration: 800 }
      )
    }
  }
  return (
    <>
      <Button
        type="text"
        size="small"
        ref={button}
        icon={<SearchOutlined />}
        aria-label={t('studio.findProperty')}
        title={t('studio.findProperty')}
        onClick={(event) => {
          const panel = event.currentTarget.closest<HTMLElement>('.studio-node-editor')
          if (panel) setFields(readFields(panel))
        }}
      />
      {fields && (
        <Select
          className="studio-finder"
          aria-label={t('studio.nextFields')}
          placeholder={t('studio.findProperty')}
          suffixIcon={null}
          prefix={<SearchOutlined />}
          options={fields.map(({ label }, value) => ({ label, value, title: label }))}
          autoFocus
          defaultOpen
          showSearch={{ optionFilterProp: 'label' }}
          notFoundContent={t('studio.noElements')}
          listHeight={230}
          onSelect={jump}
          onInputKeyDown={(event) => {
            if (event.key === 'Escape') {
              event.stopPropagation()
              setFields(undefined)
              button.current?.focus()
            }
          }}
          onOpenChange={(open) => {
            if (!open) setFields(undefined)
          }}
        />
      )}
    </>
  )
}
