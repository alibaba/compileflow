import { ArrowRightOutlined } from '@ant-design/icons'
import { Spin } from 'antd'
import { useEffect, useId, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Link } from 'react-router-dom'

import { getExecutionTrends } from '@/operate/api/monitoring'
import type { ExecutionTrend } from '@/shared/contracts'
import { createOperateMonitoringPath } from '@/shared/navigation/routes'

import styles from './ExecutionPulse.module.css'

const time = new Intl.DateTimeFormat('en-GB', { hour: '2-digit', minute: '2-digit' })
function label(point: ExecutionTrend) {
  return time.format(new Date(point.time))
}

function Trace({ points }: { points: ExecutionTrend[] }) {
  const { t } = useTranslation()
  const gradient = useId()
  const [cursor, setCursor] = useState(points.length - 1)
  const max = Math.max(1, ...points.map((item) => item.executions))
  const last = points.length - 1
  const x = (i: number) => (last ? (i / last) * 600 : 300)
  const y = (i: number) => 96 - (points[i].executions / max) * 84
  const path = points
    .map((_, i) => {
      if (i === 0) return 'M' + x(i) + ' ' + y(i)
      const dx = (x(i) - x(i - 1)) * 0.36
      return ['C', x(i - 1) + dx, y(i - 1), x(i) - dx, y(i), x(i), y(i)].join(' ')
    })
    .join(' ')
  const item = points[cursor]
  const text = t('operate.hourly', { total: item.executions, failed: item.failed })
  return (
    <>
      <div className={styles.heading}>
        <Link to={createOperateMonitoringPath('trends')}>
          {t('monitoring.executionTrends')} <ArrowRightOutlined />
        </Link>
        <span>
          {label(item)} · {text}
        </span>
      </div>
      <div className={styles.plot}>
        <svg viewBox="0 0 600 100" preserveAspectRatio="none" aria-hidden="true">
          <defs>
            <linearGradient id={gradient} x1="0" x2="0" y1="0" y2="1">
              <stop stopColor="currentColor" stopOpacity=".31" />
              <stop offset="1" stopColor="currentColor" stopOpacity=".015" />
            </linearGradient>
          </defs>
          {[12, 40, 68, 96].map((i) => (
            <path
              key={i}
              d={'M0 ' + i + ' h600'}
              stroke="currentColor"
              strokeDasharray="3 4"
              opacity=".21"
            />
          ))}
          <path
            fill={'url(#' + gradient + ')'}
            d={path + ' L' + x(last) + ' 100 L' + x(0) + ' 100 Z'}
          />
          <path
            d={path}
            fill="none"
            stroke="currentColor"
            strokeWidth="2.5"
            vectorEffect="non-scaling-stroke"
            pathLength="1"
            className={styles.trace}
          />
          <line
            x1={x(cursor)}
            x2={x(cursor)}
            y1={y(cursor)}
            y2="100"
            stroke="currentColor"
            strokeDasharray="3 3"
            opacity=".65"
          />
        </svg>
        <i style={{ left: x(cursor) / 6 + '%', top: y(cursor) + '%' }} />
        <input
          type="range"
          aria-label={t('monitoring.executionTrends')}
          min={0}
          max={last}
          value={cursor}
          aria-valuetext={label(item) + ' ' + text}
          onChange={(e) => setCursor(Number(e.target.value))}
          onPointerMove={(e) => {
            if (e.pointerType !== 'mouse') return
            const box = e.currentTarget.getBoundingClientRect()
            setCursor(
              Math.min(last, Math.max(0, Math.round(((e.clientX - box.left) * last) / box.width)))
            )
          }}
        />
      </div>
      <div className={styles.axis}>
        {points.map((point, i) =>
          i % 6 === 0 || i === last ? (
            <span key={i} style={{ left: x(i) / 6 + '%' }}>
              {label(point)}
            </span>
          ) : null
        )}
      </div>
    </>
  )
}

export default function ExecutionPulse() {
  const { t } = useTranslation()
  const [points, setPoints] = useState<ExecutionTrend[] | null>(null)
  const [failed, setFailed] = useState(false)
  useEffect(() => {
    let active = true
    getExecutionTrends({ timeRange: '24h', interval: '1h' })
      .then((rows) => {
        if (active) setPoints(rows.filter((row) => Number.isFinite(Date.parse(row.time))))
      })
      .catch(() => {
        if (active) setFailed(true)
      })
    return () => {
      active = false
    }
  }, [])
  return (
    <div className={styles.pulse}>
      {failed ? (
        <span>{t('studio.signalUnavailable')}</span>
      ) : !points ? (
        <Spin size="small" />
      ) : points.length ? (
        <Trace points={points} />
      ) : (
        <span>{t('operate.noSamples')}</span>
      )}
    </div>
  )
}
