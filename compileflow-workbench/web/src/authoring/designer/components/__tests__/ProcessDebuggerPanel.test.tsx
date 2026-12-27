import { act, fireEvent, render, screen, within } from '@testing-library/react'
import { useLayoutEffect } from 'react'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import * as flowXml from '@/shared/processes/serialization/flowXml'
import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'

import {
  createSimulationEngine,
  type ProcessSimulationEngine,
} from '../../simulation/ProcessSimulationEngine'
import ProcessDebuggerPanel from '../ProcessDebuggerPanel'

const messages = vi.hoisted(() => ({ success: vi.fn(), error: vi.fn(), info: vi.fn() }))
vi.mock('antd', async (original) => {
  const actual = await original<typeof import('antd')>()
  return { ...actual, App: { ...actual.App, useApp: () => ({ message: messages }) } }
})
vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))
vi.mock('../EngineDebugSection', () => ({ EngineDebugSection: () => null }))

function fakeEngine() {
  let state = 'ready'
  let variables = new Map<string, unknown>()
  const listeners = new Set<(event: unknown) => void>()
  return {
    start: vi.fn(),
    stepNext: vi.fn(),
    continue: vi.fn(),
    reset: vi.fn(() => {
      state = 'ready'
      variables = new Map()
    }),
    getState: () => state,
    getContext: () => ({ variables, currentNodeId: null }),
    getEvents: () => [],
    getBreakpoints: () => [],
    on: (listener: (event: unknown) => void) => listeners.add(listener),
    off: (listener: (event: unknown) => void) => listeners.delete(listener),
    enter: (nodeId: string) => {
      for (const listener of listeners) listener({ type: 'node-enter', nodeId, timestamp: 0 })
    },
    pause: () => {
      state = 'paused'
      for (const listener of listeners) listener({ type: 'breakpoint-hit', timestamp: 0 })
    },
    complete: () => {
      state = 'completed'
      variables.set('obsoleteResult', 'old-value')
    },
  }
}

const flow: UnifiedProcessDefinition = {
  id: 'old',
  code: 'old',
  name: 'Old',
  type: 'TBBPM',

  nodes: [
    { id: 'start', type: 'start', position: { x: 0, y: 0 }, properties: {} },
    { id: 'end', type: 'end', position: { x: 100, y: 0 }, properties: {} },
  ],
  connections: [{ id: 'edge', sourceId: 'start', targetId: 'end' }],
}

describe('simulation debugger caller request ownership', () => {
  beforeEach(() => vi.clearAllMocks())

  it('keeps execution event pages fixed at ten without offering an ineffective size control', () => {
    const engine = fakeEngine()
    const { container } = render(
      <ProcessDebuggerPanel
        flowDefinition={flow}
        simulationEngine={engine as unknown as ProcessSimulationEngine}
      />
    )
    act(() => {
      for (let index = 0; index < 61; index += 1) engine.enter(`event-node-${index}`)
    })
    fireEvent.click(screen.getByText('designer.debug.sim.eventLog'))
    const pagination = container.querySelector('.ant-pagination')!
    expect(pagination).toBeInTheDocument()
    expect(pagination.querySelector('.ant-pagination-options-size-changer')).toBeNull()
    const rowKeys = () =>
      [...container.querySelectorAll('.ant-table-row[data-row-key]')].map((row) =>
        row.getAttribute('data-row-key')
      )
    expect(rowKeys()).toEqual(Array.from({ length: 10 }, (_, index) => String(index + 1)))
    fireEvent.click(within(within(pagination as HTMLElement).getByTitle('2')).getByRole('button'))
    expect(pagination.querySelector('.ant-pagination-item-active')).toHaveAttribute('title', '2')
    expect(rowKeys()).toEqual(Array.from({ length: 10 }, (_, index) => String(index + 11)))
  })

  it('distinguishes a service path from a successful invocation', async () => {
    const serviceFlow: UnifiedProcessDefinition = {
      ...flow,
      nodes: [
        flow.nodes[0],
        {
          id: 'remove',
          type: 'autoTask',
          position: { x: 40, y: 0 },
          properties: {
            action: { actionType: 'class', className: 'java.util.ArrayDeque', method: 'remove' },
          },
        },
        flow.nodes[1],
      ],
      connections: [
        { id: 'in', sourceId: 'start', targetId: 'remove' },
        { id: 'out', sourceId: 'remove', targetId: 'end' },
      ],
    }
    const engine = createSimulationEngine(serviceFlow)
    render(<ProcessDebuggerPanel flowDefinition={serviceFlow} simulationEngine={engine} />)
    await act(async () =>
      fireEvent.click(screen.getByText('designer.debug.sim.start').closest('button')!)
    )
    expect(screen.getByText('designer.debug.state.traced')).toBeInTheDocument()
    expect(screen.getByText('designer.debug.sim.serviceTraceOnly')).toBeInTheDocument()
    expect(messages.success).not.toHaveBeenCalled()
  })

  it('projects external breakpoint changes without adding them to execution history', () => {
    const engine = createSimulationEngine(flow)
    render(<ProcessDebuggerPanel flowDefinition={flow} simulationEngine={engine} />)
    expect(screen.queryByRole('cell', { name: 'start' })).not.toBeInTheDocument()
    let breakpointId = ''

    act(() => {
      breakpointId = engine.addBreakpoint('start')
    })

    const breakpointRow = () => within(screen.getByRole('cell', { name: 'start' }).closest('tr')!)
    expect(
      breakpointRow().getByRole('cell', { name: 'designer.debug.enabled' })
    ).toBeInTheDocument()
    act(() => engine.toggleBreakpoint(breakpointId))
    expect(
      breakpointRow().getByRole('cell', { name: 'designer.debug.disabled' })
    ).toBeInTheDocument()
    act(() => engine.toggleBreakpoint(breakpointId))
    expect(
      breakpointRow().getByRole('cell', { name: 'designer.debug.enabled' })
    ).toBeInTheDocument()

    act(() => engine.removeBreakpoint(breakpointId))

    expect(screen.queryByRole('cell', { name: 'start' })).not.toBeInTheDocument()
    expect(engine.getBreakpoints()).toEqual([])
    expect(engine.getEvents()).toEqual([])
  })

  it('shows engine-owned breakpoint hit counts after each run', async () => {
    const engine = createSimulationEngine(flow)
    engine.addBreakpoint('start')
    render(<ProcessDebuggerPanel flowDefinition={flow} simulationEngine={engine} />)
    const breakpointRow = () => within(screen.getByRole('cell', { name: 'start' }).closest('tr')!)
    expect(breakpointRow().getByRole('cell', { name: '0' })).toBeInTheDocument()

    await act(async () =>
      fireEvent.click(screen.getByText('designer.debug.sim.start').closest('button')!)
    )

    expect(engine.getBreakpoints()[0].hitCount).toBe(1)
    expect(breakpointRow().getByRole('cell', { name: '1' })).toBeInTheDocument()

    fireEvent.click(screen.getByText('designer.debug.sim.reset').closest('button')!)
    expect(engine.getBreakpoints()[0].hitCount).toBe(1)
    expect(breakpointRow().getByRole('cell', { name: '1' })).toBeInTheDocument()
    await act(async () =>
      fireEvent.click(screen.getByText('designer.debug.sim.start').closest('button')!)
    )

    expect(engine.getBreakpoints()[0].hitCount).toBe(2)
    expect(breakpointRow().getByRole('cell', { name: '2' })).toBeInTheDocument()
  })

  it.each(['step', 'continue'] as const)(
    'preserves an own __proto__ variable after %s',
    async (operation) => {
      const declared: UnifiedProcessDefinition = {
        ...flow,
        variables: [
          { name: '__proto__', type: 'java.util.Map', inOutType: 'param' },
          { name: 'regular', type: 'Integer', inOutType: 'param' },
        ],
      }
      const engine = createSimulationEngine(declared)
      engine.addBreakpoint('start')
      render(<ProcessDebuggerPanel flowDefinition={declared} simulationEngine={engine} />)
      fireEvent.change(screen.getByRole('textbox'), {
        target: { value: '{"__proto__":{"retained":true},"regular":1}' },
      })
      await act(async () =>
        fireEvent.click(screen.getByText('designer.debug.sim.start').closest('button')!)
      )
      expect(screen.getByText('__proto__')).toBeInTheDocument()

      await act(async () =>
        fireEvent.click(screen.getByText(`designer.debug.sim.${operation}`).closest('button')!)
      )

      expect(engine.getContext().variables.get('__proto__')).toEqual({ retained: true })
      expect(screen.getByText('__proto__')).toBeInTheDocument()
      expect(screen.getByText('regular')).toBeInTheDocument()
      expect(screen.getByText(/"retained": true/)).toBeInTheDocument()
    }
  )

  it.each(['paused', 'completed'] as const)(
    'restores the engine-owned %s run when returning from engine debugging',
    async (expectedState) => {
      const declared: UnifiedProcessDefinition = {
        ...flow,
        variables: [{ name: 'retained', type: 'Integer', inOutType: 'param' }],
      }
      const engine = createSimulationEngine(declared)
      if (expectedState === 'paused') engine.addBreakpoint('start')
      render(<ProcessDebuggerPanel flowDefinition={declared} simulationEngine={engine} />)
      fireEvent.change(screen.getByRole('textbox'), {
        target: { value: '{"retained":7}' },
      })
      await act(async () =>
        fireEvent.click(screen.getByText('designer.debug.sim.start').closest('button')!)
      )
      expect(engine.getState()).toBe(expectedState)
      const events = engine.getEvents()

      fireEvent.click(screen.getByText('designer.debug.modeEngine'))
      fireEvent.click(screen.getByText('designer.debug.modeSimulation'))

      expect(screen.getByText(`designer.debug.state.${expectedState}`)).toBeInTheDocument()
      expect(screen.getByText('retained')).toBeInTheDocument()
      fireEvent.click(screen.getByText('designer.debug.sim.eventLog'))
      expect(screen.getAllByText('designer.debug.detail.node').length).toBeGreaterThan(0)
      expect(engine.getEvents()).toEqual(events)
      const continueButton = screen.getByText('designer.debug.sim.continue').closest('button')!
      if (expectedState === 'paused') {
        expect(continueButton).toBeEnabled()
        await act(async () => fireEvent.click(continueButton))
        expect(engine.getState()).toBe('completed')
        expect(screen.getByText('designer.debug.state.completed')).toBeInTheDocument()
      } else {
        expect(continueButton).toBeDisabled()
      }
    }
  )

  it('serializes the latest definition only when engine debugging is selected', () => {
    const generate = vi.spyOn(flowXml, 'generateProcessXml')
    const engine = fakeEngine() as unknown as ProcessSimulationEngine
    const view = render(<ProcessDebuggerPanel flowDefinition={flow} simulationEngine={engine} />)
    const edited = { ...flow, name: 'Current edit' }
    view.rerender(<ProcessDebuggerPanel flowDefinition={edited} simulationEngine={engine} />)
    expect(generate).not.toHaveBeenCalled()

    fireEvent.click(screen.getByText('designer.debug.modeEngine'))

    expect(generate).toHaveBeenCalledExactlyOnceWith(edited)
    generate.mockRestore()
  })

  it('detaches old engine events before the replacement layout is observable', () => {
    const oldEngine = fakeEngine()
    const newEngine = fakeEngine()
    const highlight = vi.fn()
    function Host({ replacement }: { replacement: boolean }) {
      useLayoutEffect(() => {
        if (replacement) oldEngine.enter('obsolete-node')
      }, [replacement])
      return (
        <ProcessDebuggerPanel
          flowDefinition={replacement ? { ...flow, name: 'Changed same ID' } : flow}
          simulationEngine={
            (replacement ? newEngine : oldEngine) as unknown as ProcessSimulationEngine
          }
          onHighlightNode={highlight}
        />
      )
    }
    const view = render(<Host replacement={false} />)
    view.rerender(<Host replacement />)
    expect(highlight).not.toHaveBeenCalledWith('obsolete-node')
    expect(screen.queryByText('obsolete-node')).not.toBeInTheDocument()
    act(() => newEngine.enter('current-node'))
    expect(highlight).toHaveBeenCalledWith('current-node')
    expect(screen.getByText('current-node')).toBeInTheDocument()
  })

  it.each(['', '{', 'null', '[]', '["alpha","beta"]', '7', '"value"', 'false'])(
    'rejects non-object or malformed input %j without discarding an existing run',
    async (source) => {
      const withInputs: UnifiedProcessDefinition = {
        ...flow,
        variables: [
          { name: 'retained', type: 'Integer', inOutType: 'param' },
          { name: 'corrected', type: 'java.util.Map', inOutType: 'param' },
        ],
      }
      const engine = createSimulationEngine(withInputs)
      const start = vi.spyOn(engine, 'start')
      render(<ProcessDebuggerPanel flowDefinition={withInputs} simulationEngine={engine} />)
      const input = screen.getByRole('textbox', { name: 'designer.debug.sim.initialVars' })
      const startButton = screen.getByText('designer.debug.sim.start').closest('button')!
      fireEvent.change(input, { target: { value: '{"retained":7}' } })
      await act(async () => fireEvent.click(startButton))
      expect(engine.getState()).toBe('completed')
      const events = engine.getEvents()

      fireEvent.change(input, { target: { value: source } })
      await act(async () => fireEvent.click(startButton))
      expect(start).toHaveBeenCalledTimes(1)
      expect(input).toHaveValue(source)
      expect(input).toHaveAttribute('aria-invalid', 'true')
      const feedback = document.getElementById(input.getAttribute('aria-describedby')!)
      expect(feedback).toHaveTextContent('exec.paramError')
      expect(engine.getEvents()).toEqual(events)
      expect(screen.getByText('retained')).toBeInTheDocument()
      expect(screen.getByText('designer.debug.state.completed')).toBeInTheDocument()

      fireEvent.change(input, { target: { value: '{"corrected":{"amount":2}}' } })
      expect(input).toHaveAttribute('aria-invalid', 'false')
      expect(screen.queryByText('exec.paramError')).not.toBeInTheDocument()
      await act(async () => fireEvent.click(startButton))
      expect(start).toHaveBeenCalledTimes(2)
      expect(engine.getContext().variables.get('corrected')).toEqual({ amount: 2 })
      expect(engine.getContext().variables.get('retained')).toBeNull()
      expect(screen.getByText('corrected')).toBeInTheDocument()
    }
  )

  it('checks the live model for blocking issues before starting a simulation', async () => {
    const engine = fakeEngine()
    render(
      <ProcessDebuggerPanel
        flowDefinition={{ ...flow, code: 'invalid code' }}
        simulationEngine={engine as unknown as ProcessSimulationEngine}
      />
    )
    await act(async () =>
      fireEvent.click(screen.getByText('designer.debug.sim.start').closest('button')!)
    )
    expect(messages.error).toHaveBeenCalledWith('designer.debug.sim.invalidProcess')
    expect(engine.start).not.toHaveBeenCalled()
    expect(messages.success).not.toHaveBeenCalled()
  })

  it('still displays and notifies a current successful start', async () => {
    const engine = fakeEngine()
    engine.start.mockResolvedValue({
      state: 'completed',
      finalVariables: { currentResult: 'value' },
    })
    render(
      <ProcessDebuggerPanel
        flowDefinition={flow}
        simulationEngine={engine as unknown as ProcessSimulationEngine}
      />
    )
    await act(async () =>
      fireEvent.click(screen.getByText('designer.debug.sim.start').closest('button')!)
    )
    expect(screen.getByText('currentResult')).toBeInTheDocument()
    expect(screen.getByText('designer.debug.state.completed')).toBeInTheDocument()
    expect(messages.success).toHaveBeenCalledOnce()
  })

  it.each(
    (['start', 'stepNext', 'continue'] as const).flatMap((operation) =>
      (['reset', 'document', 'engine', 'unmount'] as const).flatMap((invalidate) =>
        (['resolve', 'reject'] as const).map((outcome) => ({ operation, invalidate, outcome }))
      )
    )
  )(
    'ignores obsolete $operation $outcome after $invalidate',
    async ({ operation, invalidate, outcome }) => {
      const engine = fakeEngine()
      let finish!: (value: unknown) => void
      let fail!: (error: Error) => void
      const pending = new Promise((resolve, reject) => {
        finish = resolve
        fail = reject
      })
      engine[operation].mockReturnValue(pending)
      const props = {
        flowDefinition: flow,
        simulationEngine: engine as unknown as ProcessSimulationEngine,
      }
      const view = render(<ProcessDebuggerPanel {...props} />)
      if (operation !== 'start') act(() => engine.pause())
      const label = operation === 'stepNext' ? 'step' : operation
      fireEvent.click(screen.getByText(`designer.debug.sim.${label}`).closest('button')!)
      expect(engine[operation]).toHaveBeenCalledOnce()
      if (invalidate === 'reset')
        fireEvent.click(screen.getByText('designer.debug.sim.reset').closest('button')!)
      if (invalidate === 'document')
        view.rerender(
          <ProcessDebuggerPanel {...props} flowDefinition={{ ...flow, id: 'new', code: 'new' }} />
        )
      if (invalidate === 'engine')
        view.rerender(
          <ProcessDebuggerPanel
            {...props}
            simulationEngine={fakeEngine() as unknown as ProcessSimulationEngine}
          />
        )
      if (invalidate === 'unmount') view.unmount()
      if (invalidate === 'document') {
        act(() => engine.enter('obsolete-node'))
        expect(screen.queryByText('obsolete-node')).not.toBeInTheDocument()
      }
      await act(async () => {
        engine.complete()
        if (outcome === 'resolve')
          finish({ state: 'completed', finalVariables: { obsoleteResult: 'old-value' } })
        else fail(new Error('obsolete failure'))
        await pending.catch(() => {})
      })
      expect(messages.error).not.toHaveBeenCalled()
      expect(messages.success).not.toHaveBeenCalled()
      expect(screen.queryByText('obsoleteResult')).not.toBeInTheDocument()
      if (invalidate !== 'unmount')
        expect(screen.getByText('designer.debug.state.ready')).toBeInTheDocument()
    }
  )
})
