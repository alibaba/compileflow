export type DockSide = 'left' | 'right'
export const DOCK_WIDTH_LIMITS = { left: [184, 320], right: [280, 440] } as const

export function clampDockWidth(side: DockSide, width: number): number {
  const [min, max] = DOCK_WIDTH_LIMITS[side]
  return Math.round(Math.min(max, Math.max(min, width)))
}

export interface DockBudget {
  leftWidth: number
  rightWidth: number
  leftMax: number
  rightMax: number
}

/** Compact panes overlay the canvas; docked panes share a single canvas budget. */
export function allocateDockBudget(
  width: number,
  compact: boolean,
  leftPreferred: number,
  rightPreferred: number,
  leftCollapsed: boolean,
  rightCollapsed: boolean
): DockBudget {
  if (compact) return { leftWidth: 244, rightWidth: 328, leftMax: 244, rightMax: 328 }
  const [leftMin, leftMax] = DOCK_WIDTH_LIMITS.left
  const [rightMin, rightMax] = DOCK_WIDTH_LIMITS.right
  const available = Math.max(0, Math.floor(width - Math.max(480, width * 0.55)) - 2)
  const left = clampDockWidth('left', leftPreferred)
  const right = clampDockWidth('right', rightPreferred)
  if (leftCollapsed || rightCollapsed) {
    const lMax = Math.max(leftMin, Math.min(leftMax, available))
    const rMax = Math.max(rightMin, Math.min(rightMax, available))
    return {
      leftWidth: Math.min(left, lMax),
      rightWidth: Math.min(right, rMax),
      leftMax: lMax,
      rightMax: rMax,
    }
  }
  const extra = Math.max(0, available - leftMin - rightMin)
  const wanted = left - leftMin + right - rightMin
  const share = wanted > extra && wanted > 0 ? extra / wanted : 1
  const l = leftMin + Math.floor((left - leftMin) * share)
  const r = rightMin + Math.floor((right - rightMin) * share)
  return {
    leftWidth: l,
    rightWidth: r,
    leftMax: Math.max(l, Math.min(leftMax, available - r)),
    rightMax: Math.max(r, Math.min(rightMax, available - l)),
  }
}
