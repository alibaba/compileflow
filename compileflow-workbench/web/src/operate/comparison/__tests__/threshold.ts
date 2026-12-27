import type { AcceptanceContract } from '../contract'
import type { ComparisonReport } from '../report'

// Regression expectations allow the promotion. Independent checks flag the threshold.
export function threshold(showValues = true): ComparisonReport & { contract: AcceptanceContract } {
  const example = {
    sample: 2,
    conflictingCases: [1],
    at: showValues ? '1500' : null,
    previousAt: null,
    previous: null,
    before: showValues ? '1350' : null,
    after: showValues ? '1200' : null,
  }
  return {
    schemaVersion: 1,
    model: 'TBBPM',
    code: 'quote',
    beforeDigest: 'a'.repeat(64),
    afterDigest: 'b'.repeat(64),
    casesSha256: 'c'.repeat(64),
    showValues,
    calls: [],
    cases: [
      {
        number: 1,
        name: showValues ? 'Gold' : null,
        status: 'CHANGED',
        beforeStatus: 'PASS',
        afterStatus: 'PASS',
        fields: ['payableCents'],
        before: showValues ? { payableCents: '1350' } : null,
        after: showValues ? { payableCents: '1200' } : null,
        beforeCalls: [],
        afterCalls: [],
      },
    ],
    passed: 1,
    failed: 0,
    changed: 1,
    incomplete: 0,
    requireCallCoverage: false,
    coverageGaps: 0,
    verdict: 'FAIL',
    contract: {
      sha256: 'd'.repeat(64),
      status: 'FAIL',
      probes: [
        {
          id: 'gold-threshold',
          vary: 'subtotalCents',
          samples: 3,
          rules: [
            {
              kind: 'NON_DECREASING',
              field: 'payableCents',
              limit: null,
              violations: 1,
              incomplete: 0,
              firstViolation: {
                ...example,
                conflictingCases: [],
                previousAt: showValues ? '1499' : null,
                previous: showValues ? '1350' : null,
              },
              firstIncomplete: null,
            },
            {
              kind: 'MAX_DECREASE',
              field: 'payableCents',
              limit: showValues ? '100' : null,
              violations: 2,
              incomplete: 0,
              firstViolation: example,
              firstIncomplete: null,
            },
          ],
        },
      ],
    },
  }
}
