import { render, screen } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'

import ValidationResultPanel from '../ValidationResultPanel'

vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))

describe('authoring and server execution boundary', () => {
  it('keeps a Durable timer authorable while identifying validation as local model checks', () => {
    render(
      <ValidationResultPanel
        flowDefinition={{
          id: 'timer',
          code: 'timer',
          name: 'Timer',
          type: 'TBBPM',
          variables: [],
          nodes: [
            { id: 's', type: 'start', position: { x: 0, y: 0 }, properties: {} },
            {
              id: 'timer',
              type: 'timerTask',
              position: { x: 80, y: 0 },
              properties: { duration: 'PT5M' },
            },
            { id: 'e', type: 'end', position: { x: 220, y: 0 }, properties: {} },
          ],
          connections: [
            { id: 'st', sourceId: 's', targetId: 'timer' },
            { id: 'te', sourceId: 'timer', targetId: 'e' },
          ],
        }}
      />
    )
    expect(screen.getByText('designer.validation.passed')).toBeInTheDocument()
    expect(screen.getByText('designer.validation.executionBoundary')).toBeInTheDocument()
    expect(screen.getByText('designer.validation.passedDesc')).toBeInTheDocument()
  })
})
