import { Children, type ReactNode } from 'react'

import styles from './HubSurface.module.css'

export function HubSurface({ children, className }: { children: ReactNode; className?: string }) {
  return (
    <div className={[styles.surface, className].filter(Boolean).join(' ')} data-hub-surface="true">
      {children}
    </div>
  )
}

export function HubSection({
  title,
  description,
  children,
  className,
}: {
  title?: string
  description?: string
  children: ReactNode
  className?: string
}) {
  return (
    <section className={[styles.section, className].filter(Boolean).join(' ')}>
      {(title || description) && (
        <header className={styles.sectionHeader}>
          {title && <h2 className={styles.sectionTitle}>{title}</h2>}
          {description && <p className={styles.sectionDesc}>{description}</p>}
        </header>
      )}
      {children}
    </section>
  )
}

export type HubRowAccent = 'learn' | 'build' | 'operate' | 'primary' | 'success' | 'warning'

const accentMap: Record<HubRowAccent, string> = {
  learn: styles.accentLearn,
  build: styles.accentBuild,
  operate: styles.accentOperate,
  primary: styles.accentPrimary,
  success: styles.accentSuccess,
  warning: styles.accentWarning,
}

export function HubActionGrid({
  children,
  variant = 'grid',
}: {
  children: ReactNode
  variant?: 'grid' | 'list'
}) {
  return (
    <ul className={variant === 'list' ? styles.actionList : styles.actionGrid}>
      {Children.map(children, (child) => (
        <li className={styles.actionItem}>{child}</li>
      ))}
    </ul>
  )
}

export function HubAction({
  icon,
  title,
  description,
  action,
  accent = 'primary',
  onClick,
  ariaLabel,
}: {
  icon: ReactNode
  title: string
  description: string
  action: ReactNode
  accent?: HubRowAccent
  onClick: () => void
  ariaLabel?: string
}) {
  return (
    <button
      type="button"
      className={`${styles.action} ${accentMap[accent]}`}
      onClick={onClick}
      aria-label={ariaLabel}
    >
      <span className={styles.actionIcon} aria-hidden="true">
        {icon}
      </span>
      <span className={styles.actionCopy}>
        <span className={styles.actionTitle}>{title}</span>
        <span className={styles.actionDescription}>{description}</span>
        <span className={styles.actionLink}>{action}</span>
      </span>
    </button>
  )
}

export function HubPanel({ children, className }: { children: ReactNode; className?: string }) {
  return (
    <section className={[styles.panel, className].filter(Boolean).join(' ')}>{children}</section>
  )
}

export function HubMetrics({
  children,
  compact = false,
}: {
  children: ReactNode
  compact?: boolean
}) {
  return (
    <div className={compact ? `${styles.metrics} ${styles.metricsCompact}` : styles.metrics}>
      {children}
    </div>
  )
}
