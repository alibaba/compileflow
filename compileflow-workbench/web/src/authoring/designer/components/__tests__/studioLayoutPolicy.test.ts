import { allocateDockBudget } from '../studioLayoutPolicy'

describe('studio layout budget', () => {
  it.each([1201, 1280, 1440, 1920])(
    'preserves at least 55%% of the %ipx desktop canvas at maximum preferences',
    (width) => {
      const budget = allocateDockBudget(width, false, 320, 440, false, false)
      expect(width - budget.leftWidth - budget.rightWidth - 2).toBeGreaterThanOrEqual(width * 0.55)
      expect(budget.leftWidth).toBeGreaterThanOrEqual(184)
      expect(budget.rightWidth).toBeGreaterThanOrEqual(280)
      expect(budget.leftMax).toBeGreaterThanOrEqual(budget.leftWidth)
      expect(budget.rightMax).toBeGreaterThanOrEqual(budget.rightWidth)
    }
  )
  it('retains the default 900px desktop canvas and preferred widths when space is sufficient', () => {
    expect(allocateDockBudget(1440, false, 228, 312, false, false)).toMatchObject({
      leftWidth: 228,
      rightWidth: 312,
    })
  })
  it('reports a real, usable separator range for a single inspector', () => {
    const budget = allocateDockBudget(1024, false, 320, 440, true, false)
    expect(budget.rightWidth).toBe(440)
    expect(budget.rightMax).toBe(440)
    expect(allocateDockBudget(1024, false, 320, 424, true, false).rightWidth).toBe(424)
  })
})
