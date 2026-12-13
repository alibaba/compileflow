import type { ReactNode } from 'react'

import styles from './StudioStage.module.css'

/** High-emphasis workspace surface. Decoration never encodes execution state. */
export function StudioStage({
  children,
  className,
  variant = 'hero',
}: {
  children: ReactNode
  className?: string
  variant?: 'hero' | 'workspace'
}) {
  return (
    <section
      className={`${styles.stage} ${variant === 'workspace' ? styles.workspace : ''} ${className ?? ''}`}
      data-stage-variant={variant}
    >
      {children}
    </section>
  )
}
