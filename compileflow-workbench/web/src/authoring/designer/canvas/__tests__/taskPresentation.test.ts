import { describe, expect, it } from 'vitest'

import { taskPresentation, taskPresentationChanged } from '../taskPresentation'

describe('taskPresentation', () => {
  it('only exposes declared events and timer values', () => {
    expect(taskPresentation('waitTask', { event: 'approved' })).toEqual({
      effect: false,
      detail: 'approved',
    })
    expect(taskPresentation('timerTask', { duration: 'PT5S' })).toEqual({
      effect: false,
      detail: 'PT5S',
    })
    expect(taskPresentation('timerTask', { wakeAt: '2030-01-01T00:00:00Z' }).detail).toBe(
      '2030-01-01T00:00:00Z'
    )
    expect(
      taskPresentation('timerTask', { durationExpression: 'arbitrary code' }).detail
    ).toBeUndefined()
  })
  it('distinguishes explicitly declared Effect without displaying source code or inferring runtime state', () => {
    expect(
      taskPresentation('scriptTask', {
        action: {
          actionType: 'script',
          execution: 'effect',
          language: 'qlexpress',
          source: 'secret',
        },
      })
    ).toEqual({ effect: true, detail: 'qlexpress' })
    expect(
      taskPresentation('autoTask', {
        action: { actionType: 'bean', bean: 'orderService', method: 'check' },
      })
    ).toEqual({ effect: false, detail: 'orderService.check' })
    expect(
      taskPresentation('autoTask', {
        action: { actionType: 'class', className: 'com.example.OrderService', method: 'check' },
      }).detail
    ).toBe('OrderService.check')
  })
  it('detects edits, deletions and execution changes while ignoring irrelevant script source', () => {
    expect(taskPresentationChanged('waitTask', { event: 'first' }, { event: 'second' })).toBe(true)
    expect(taskPresentationChanged('waitTask', { event: 'first' }, {})).toBe(true)
    const action = { actionType: 'script', language: 'qlexpress' }
    expect(
      taskPresentationChanged(
        'scriptTask',
        { action },
        { action: { ...action, execution: 'effect' } }
      )
    ).toBe(true)
    expect(
      taskPresentationChanged(
        'scriptTask',
        { action: { ...action, source: 'a' } },
        { action: { ...action, source: 'b' } }
      )
    ).toBe(false)
  })
  it('bounds displayed metadata and keeps malformed imports safe', () => {
    expect(taskPresentation('waitTask', { event: 'a'.repeat(200) }).detail).toHaveLength(120)
    expect(taskPresentation('autoTask', { action: [] })).toEqual({
      effect: false,
      detail: undefined,
    })
    expect(taskPresentation('waitTask', { event: { value: 'bad' } }).detail).toBeUndefined()
  })
})
