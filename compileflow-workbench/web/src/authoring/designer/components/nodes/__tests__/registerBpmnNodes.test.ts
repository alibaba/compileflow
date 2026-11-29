import { beforeEach, describe, expect, it, vi } from 'vitest'

const { register } = vi.hoisted(() => ({ register: vi.fn() }))
vi.mock('@antv/x6-react-shape', () => ({ register }))

describe('BPMN shape registration', () => {
  beforeEach(() => {
    vi.resetModules()
    register.mockReset()
  })

  it('propagates a failed registration and marks completion only after every shape succeeds', async () => {
    const failure = new Error('shape registration failed')
    register
      .mockImplementationOnce(() => undefined)
      .mockImplementationOnce(() => {
        throw failure
      })
    const { registerBpmnNodes } = await import('../registerBpmnNodes')

    expect(() => registerBpmnNodes()).toThrow(failure)
    expect(register).toHaveBeenCalledTimes(2)

    register.mockClear()
    registerBpmnNodes()
    const registeredShapes = register.mock.calls.map(([configuration]) => configuration.shape)
    expect(registeredShapes).toEqual([
      'bpmn-start-event',
      'bpmn-end-event',
      'bpmn-service-task',
      'bpmn-script-task',
      'bpmn-receive-task',
      'bpmn-exclusive-gateway',
      'bpmn-parallel-gateway',
      'bpmn-inclusive-gateway',
      'bpmn-call-activity',
      'bpmn-sub-process',
    ])
    registerBpmnNodes()
    expect(register).toHaveBeenCalledTimes(registeredShapes.length)
  })
})
