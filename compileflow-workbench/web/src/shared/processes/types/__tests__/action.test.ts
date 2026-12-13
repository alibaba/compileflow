import { describe, expect, it } from 'vitest'

import {
  applyVariableMappingUpdate,
  type InputMapping,
  type VariableMapping,
  mappingReferenceUpdate,
  mappingSourceUpdate,
  mappingValueConflict,
  mappingValueUpdate,
  mappingDirectionUpdate,
} from '../action'

const INPUT_WITH_SOURCE: InputMapping = {
  target: 'quantity',
  dataType: 'java.lang.Integer',
  direction: 'input',
  source: 'order.quantity',
}

describe('variable mapping source', () => {
  it('keeps source and literal default mutually exclusive', () => {
    expect(mappingValueUpdate(INPUT_WITH_SOURCE, '')).toEqual({
      value: '',
      source: undefined,
    })

    expect(
      mappingSourceUpdate({ ...INPUT_WITH_SOURCE, source: undefined, value: '1' }, 'order.quantity')
    ).toEqual({
      source: 'order.quantity',
      value: undefined,
    })
  })

  it('distinguishes an empty String default from an absent default', () => {
    const withEmptyDefault = {
      ...INPUT_WITH_SOURCE,
      source: undefined,
      value: '',
    }

    expect(mappingValueConflict(withEmptyDefault)).toBeUndefined()
    expect(mappingValueUpdate(withEmptyDefault, undefined)).toEqual({
      value: undefined,
      source: undefined,
    })
  })

  it('removes defaults and invalid targets when switching to an output mapping', () => {
    expect(
      mappingDirectionUpdate(
        {
          ...INPUT_WITH_SOURCE,
          value: '1',
        },
        'output',
        ['result'],
        false
      )
    ).toEqual({
      direction: 'output',
      source: undefined,
      target: '',
      dataType: 'java.lang.Integer',
      value: undefined,
    })
  })

  it('preserves a declared process target for an output mapping', () => {
    expect(mappingDirectionUpdate(INPUT_WITH_SOURCE, 'output', ['order.quantity'], false)).toEqual({
      direction: 'output',
      source: undefined,
      target: 'order.quantity',
      dataType: 'java.lang.Integer',
      value: undefined,
    })
  })
})

describe('variable mapping runtime drafts', () => {
  const runtimeDraft = {
    direction: 'sideways',
    target: 'argument',
    source: 'result',
    dataType: 'java.lang.String',
    value: 'retained literal',
    metadata: 'effectId',
  } as unknown as VariableMapping

  it.each(['sideways', '', undefined])(
    'preserves unknown direction %j and unrelated fields when changing the data type',
    (direction) => {
      const draft = { ...runtimeDraft, direction } as VariableMapping
      const before = structuredClone(draft)

      expect(applyVariableMappingUpdate(draft, { dataType: 'java.lang.Object' })).toStrictEqual({
        ...before,
        dataType: 'java.lang.Object',
      })
      expect(draft).toStrictEqual(before)
    }
  )

  it.each(['sideways', '', undefined])(
    'preserves unknown direction %j and source choices when editing the reference',
    (direction) => {
      const draft = { ...runtimeDraft, direction } as VariableMapping
      const before = structuredClone(draft)

      expect(
        applyVariableMappingUpdate(draft, mappingReferenceUpdate(draft, 'nextTarget'))
      ).toStrictEqual({ ...before, target: 'nextTarget' })
      expect(draft).toStrictEqual(before)
    }
  )

  it.each([false, true])(
    'applies an explicit input direction selection for a process call: %s',
    (processCall) => {
      expect(
        applyVariableMappingUpdate(
          runtimeDraft,
          mappingDirectionUpdate(runtimeDraft, 'input', ['result'], processCall)
        )
      ).toStrictEqual({
        direction: 'input',
        target: 'result',
        source: 'argument',
        dataType: processCall ? undefined : 'java.lang.String',
        value: 'retained literal',
        metadata: 'effectId',
      })
    }
  )

  it.each([false, true])(
    'applies an explicit output direction selection for a process call: %s',
    (processCall) => {
      expect(
        applyVariableMappingUpdate(
          runtimeDraft,
          mappingDirectionUpdate(runtimeDraft, 'output', ['result'], processCall)
        )
      ).toStrictEqual({
        direction: 'output',
        target: 'result',
        source: processCall ? 'argument' : undefined,
        dataType: processCall ? undefined : 'java.lang.String',
      })
    }
  )
})
