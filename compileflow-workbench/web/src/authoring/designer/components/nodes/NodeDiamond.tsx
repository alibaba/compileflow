import { useId } from 'react'

/** Keep the gateway outline in SVG; CSS rotation creates a misplaced WebKit paint layer. */
export function NodeDiamond({ icon, label }: { icon: string; label: string }) {
  const gradientId = useId()

  return (
    <div className="node-diamond">
      <svg
        className="node-diamond-shape"
        viewBox="0 0 100 100"
        preserveAspectRatio="none"
        aria-hidden="true"
        focusable="false"
      >
        <defs>
          <linearGradient id={gradientId} x1="0%" y1="0%" x2="100%" y2="100%">
            <stop className="node-diamond-gradient-start" offset="0%" />
            <stop className="node-diamond-gradient-end" offset="100%" />
          </linearGradient>
        </defs>
        <polygon
          className="node-diamond-outline"
          points="50,3 97,50 50,97 3,50"
          fill={`url(#${gradientId})`}
          strokeWidth="3"
          strokeLinejoin="round"
        />
      </svg>
      <div className="node-diamond-content">
        <div className="node-icon" aria-hidden="true">
          {icon}
        </div>
        <div className="node-label" title={label}>
          {label}
        </div>
      </div>
    </div>
  )
}
