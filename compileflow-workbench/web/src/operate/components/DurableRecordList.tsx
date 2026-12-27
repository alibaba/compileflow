import { Empty, Spin } from 'antd'
import { Fragment, type ReactNode } from 'react'

import styles from './DurableRecordList.module.css'

export interface DurableRecord {
  key: string
  title: ReactNode
  status?: ReactNode
  fields: { key: string; label: ReactNode; value: ReactNode }[]
  action?: ReactNode
}

/** Keep identities, values and actions readable when a wide data table cannot fit. */
export function DurableRecordList({
  label,
  records,
  loading,
  emptyText,
}: {
  label: string
  records: DurableRecord[]
  loading: boolean
  emptyText: string
}) {
  return (
    <Spin spinning={loading}>
      {records.length === 0 ? (
        <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={emptyText} />
      ) : (
        <ul className={styles.list} aria-label={label}>
          {records.map((record) => (
            <li key={record.key} className={styles.item}>
              <div className={styles.heading}>
                <strong>{record.title}</strong>
                {record.status}
              </div>
              <dl className={styles.fields}>
                {record.fields.map((field) => (
                  <Fragment key={field.key}>
                    <dt>{field.label}</dt>
                    <dd>{field.value}</dd>
                  </Fragment>
                ))}
              </dl>
              {record.action && <div className={styles.actions}>{record.action}</div>}
            </li>
          ))}
        </ul>
      )}
    </Spin>
  )
}
