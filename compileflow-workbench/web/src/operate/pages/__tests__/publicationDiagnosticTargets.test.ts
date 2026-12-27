import { describe, expect, it } from 'vitest'

import { readPublicationDiagnosticState } from '@/shared/navigation/publicationDiagnostic'

import { publicationDiagnosticTargets } from '../publicationDiagnosticTargets'

const revision = '00000000-0000-4000-8000-000000000001'
const code = 'order.review'
const diagnostic = {
  problemCode: 'DURABLE_ACTION_SIGNATURE_INVALID',
  safeMessage: 'Review the definition.',
  nodeId: 'review',
  fieldPath: 'action.method',
  rawMessage: 'private-source',
}
const item = { status: 'FAIL', diagnostic }

function response(report: unknown, status = 422, problem = 'PROCESS_PREFLIGHT_FAILED') {
  return { isAxiosError: true, response: { status, data: { code: problem, preflight: report } } }
}
function failure(items: unknown[], processCode = code, overallStatus = 'FAIL') {
  return response({ code: processCode, overallStatus, items })
}

describe('publication diagnostic target identity', () => {
  it('preserves only the exact submitted revision and safe location, deduplicating repeated stages', () => {
    const targets = publicationDiagnosticTargets(failure([item, item]), code, revision)
    expect(targets).toEqual([
      {
        processCode: code,
        revision,
        nodeId: 'review',
        problemCode: diagnostic.problemCode,
        fieldPath: diagnostic.fieldPath,
      },
    ])
    expect(readPublicationDiagnosticState({ publicationDiagnostic: targets[0] }, code)).toEqual(
      targets[0]
    )
    expect(
      readPublicationDiagnosticState({ publicationDiagnostic: targets[0] }, 'other')
    ).toBeNull()
    expect(readPublicationDiagnosticState({ publicationDiagnostic: targets[0] }, null)).toBeNull()
  })

  it.each([
    failure([item], 'another.flow'),
    failure([item], code, 'PASS'),
    failure([{ ...item, status: 'PASS' }]),
    failure([{ ...item, diagnostic: { ...diagnostic, nodeId: undefined } }]),
    failure([{ ...item, diagnostic: { ...diagnostic, nodeId: 'review\n' } }]),
    failure([{ ...item, diagnostic: { ...diagnostic, safeMessage: '' } }]),
    failure([{ ...item, diagnostic: { ...diagnostic, problemCode: 'bad code' } }]),
    response({ code, overallStatus: 'FAIL', items: [item] }, 409),
    response({ code, overallStatus: 'FAIL', items: [item] }, 422, 'OTHER_ERROR'),
    failure([null, {}, 'invalid']),
  ])('does not manufacture a location for a mismatched or incomplete report', (error) => {
    expect(publicationDiagnosticTargets(error, code, revision)).toEqual([])
  })

  it('never accepts an invalid revision or a child-only location', () => {
    expect(publicationDiagnosticTargets(failure([item]), code, revision + '\n')).toEqual([])
    expect(publicationDiagnosticTargets(failure([item]), code, 'latest')).toEqual([])
    expect(
      publicationDiagnosticTargets(
        failure([
          {
            ...item,
            diagnostic: { problemCode: diagnostic.problemCode, safeMessage: 'Child failure.' },
          },
        ]),
        code,
        revision
      )
    ).toEqual([])
  })
})
