import { useTranslation } from 'react-i18next'

import styles from './ConflictingScheduleValues.module.css'

interface ConflictingScheduleValuesProps {
  entries: readonly { label: string; value: unknown }[]
}

export function ConflictingScheduleValues({ entries }: ConflictingScheduleValuesProps) {
  const { t } = useTranslation()

  return (
    <section
      className={styles.conflict}
      aria-label={t('designer.props.common.scheduleConflictValues')}
    >
      <p className={styles.help}>{t('designer.props.common.scheduleConflictHelp')}</p>
      <dl className={styles.values}>
        {entries.map(({ label, value }) => (
          <div key={label} className={styles.entry}>
            <dt>{label}</dt>
            <dd>
              {typeof value === 'string' ? (
                <code>{value.trim() ? value : JSON.stringify(value)}</code>
              ) : (
                <span>{t('designer.props.common.propertyValueInvalidShape')}</span>
              )}
            </dd>
          </div>
        ))}
      </dl>
    </section>
  )
}
