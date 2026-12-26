import { useId } from 'react'

export function EngineArt({ kind }: { kind: 'process' | 'deploy' | 'durable' }) {
  const id = useId().replace(/:/g, '')
  const top = `url(#${id})`
  const slab = 'M-47 -4L-7 -26Q0 -30 7 -26L47 -4Q54 0 47 4L7 26Q0 30 -7 26L-47 4Q-54 0 -47 -4Z'
  return (
    <svg aria-hidden="true" viewBox="0 0 144 108" fill="none">
      <defs>
        <linearGradient id={id} x2=".28" y2="1">
          <stop stopColor="white" />
          <stop offset=".52" stopColor="currentColor" stopOpacity=".65" />
          <stop offset="1" stopColor="currentColor" />
        </linearGradient>
      </defs>
      <g stroke="currentColor" opacity=".17" strokeWidth=".9">
        <path d="M3 62L75 102 142 65 M14 86L120 27 M26 28L134 88M1 43L109 103M37 102L143 42" />
        <circle cx="26" cy="28" r="2" fill="currentColor" />
        <circle cx="134" cy="88" r="2" fill="currentColor" />
      </g>
      <g transform="translate(73 64)" stroke="currentColor">
        <path d={slab} fill="currentColor" opacity=".15" transform="translate(0 10)" />
        <path d={slab} fill={top} opacity=".55" />
        <path d={slab} fill={top} transform="translate(0 -8)" stroke="white" />
        {kind === 'process' && (
          <g transform="translate(0 -21)">
            <path d={slab} fill="currentColor" stroke="white" transform="translate(0 5)" />
            <path d={slab} fill={top} stroke="white" />
            <path d="M5 -17L-22 3H-4L-12 18L22 -5H4L14 -17Z" stroke="none" fill="white" />
          </g>
        )}
        {kind === 'deploy' && (
          <>
            <path d="M0 -18V-9L-24 -23V-34M0 -9L24 -23V-34" stroke="white" strokeWidth="3" />
            {[-24, 24, 0].map((x) => (
              <g key={x} transform={`translate(${x} ${x ? -44 : -22})`} stroke="white">
                <path d="M-17 0V17L0 27L17 17V0Z" fill="currentColor" />
                <path d="M-17 0L0 -10L17 0L0 10Z" fill={top} />
                <path d="M0 10V27L-17 17V0Z" fill="#fff" opacity=".35" />
              </g>
            ))}
          </>
        )}
        {kind === 'durable' && (
          <g transform="translate(3 -29) skewY(-14)" strokeWidth="3">
            <ellipse rx="25" ry="29" cx="-7" cy="-1" fill="currentColor" />
            <ellipse rx="25" ry="29" fill={top} stroke="white" />
            <path d="M0 -16V1L11 9" stroke="white" strokeLinecap="round" />
            <path d="M31 -13Q45 13 21 29M22 18L20 30L32 29" strokeLinecap="round" strokeWidth="2" />
          </g>
        )}
      </g>
    </svg>
  )
}

export function FlowSignature({ className }: { className: string }) {
  return (
    <svg aria-hidden="true" className={className} viewBox="0 0 236 24" fill="none">
      <defs>
        <linearGradient id="signature-ink">
          <stop stopColor="#8962ff" />
          <stop offset=".6" stopColor="#5751ff" />
          <stop offset="1" stopColor="#19bfff" />
        </linearGradient>
      </defs>
      <g stroke="url(#signature-ink)" strokeWidth="3.5" strokeLinecap="round">
        <path pathLength="1" d="M5 16 Q41 6 99 10 C133 12 138 20 164 17 S194 6 226 7" />
        <path pathLength="1" d="M99 10 C132 11 149 -2 177 6 Q194 12 207 9" />
      </g>
      <circle cx="227" cy="7" r="7" fill="#19bfff" opacity=".2" />
      <circle cx="227" cy="7" r="4" fill="#19bfff" />
    </svg>
  )
}
