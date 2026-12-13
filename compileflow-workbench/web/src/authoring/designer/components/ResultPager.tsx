import { LeftOutlined, RightOutlined } from '@ant-design/icons'
import { useTranslation } from 'react-i18next'

import './ResultPager.css'

export function ResultPager({
  page,
  pages,
  start,
  end,
  total,
  onChange,
  label,
}: {
  page: number
  pages: number
  start: number
  end: number
  total: number
  onChange: (page: number) => void
  label?: string
}) {
  const { t } = useTranslation()
  if (pages <= 1) return null
  return (
    <div className="designer-result-pager" role={label ? 'group' : undefined} aria-label={label}>
      <span aria-live="polite" aria-atomic="true">
        {t('studio.resultRange', { start, end, total })}
      </span>
      <div className="designer-result-pager-actions">
        <button
          type="button"
          disabled={page === 0}
          aria-label={t('common.previousPage')}
          onClick={() => onChange(page - 1)}
        >
          <LeftOutlined aria-hidden="true" />
        </button>
        <button
          type="button"
          disabled={page === pages - 1}
          aria-label={t('common.nextPage')}
          onClick={() => onChange(page + 1)}
        >
          <RightOutlined aria-hidden="true" />
        </button>
      </div>
    </div>
  )
}
