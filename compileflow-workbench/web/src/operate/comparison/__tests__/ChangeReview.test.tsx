import { act, fireEvent, screen, within } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'

import i18n from '@/shared/i18n'
import { renderWithAntd } from '@/test/renderWithAntd'

import ChangeReview from '../ChangeReview'
import type { ComparisonCase, ComparisonReport } from '../report'

import { threshold } from './threshold'

const passing: ComparisonCase = {
  number: 1,
  name: null,
  status: 'UNCHANGED',
  beforeStatus: 'PASS',
  afterStatus: 'PASS',
  beforeCalls: [0],
  afterCalls: [0],
  fields: [],
  before: null,
  after: null,
}
const report: ComparisonReport = {
  schemaVersion: 1,
  casesSha256: 'd'.repeat(64),
  verdict: 'PASS',
  contract: null,
  model: 'TBBPM',
  code: 'order.quote',
  beforeDigest: 'a'.repeat(64),
  afterDigest: 'a'.repeat(64),
  calls: [
    {
      caller: 'order.quote',
      nodeId: 'priceOrder',
      before: 'price',
      after: 'price',
      beforeDigest: 'b'.repeat(64),
      afterDigest: 'c'.repeat(64),
      status: 'CHANGED',
    },
  ],
  cases: [passing],
  passed: 1,
  failed: 0,
  changed: 0,
  incomplete: 0,
  showValues: false,
  requireCallCoverage: true,
  coverageGaps: 0,
}

function choose(file?: Partial<File>) {
  const input = screen.getByLabelText(/选择对比报告|更换报告|Choose report|Replace report/)
  fireEvent.change(input, { target: { files: file ? [file] : [] } })
}

const bytes = (data: unknown) => new TextEncoder().encode(JSON.stringify(data)).buffer
async function read(data: unknown) {
  choose({ arrayBuffer: async () => bytes(data) })
  await screen.findByTestId('comparison-case')
}

const button = (name: string) => screen.getByRole('button', { name })
const cases = () => screen.getAllByTestId('comparison-case')

describe('browser-only change review', () => {
  it('keeps passing cases distinct from the overall verdict and shows the first failing pair', async () => {
    renderWithAntd(<ChangeReview />)
    const data = threshold()
    await read(data)
    expect(screen.getByText('本次检查未通过')).toBeVisible()
    expect(screen.getByText('1 / 1')).toBeVisible()
    expect(screen.getByText('独立业务验收', { selector: 'h3' })).toBeVisible()
    const [step, bound] = screen.getAllByTestId('comparison-rule')
    expect(step).toHaveTextContent('首个反例 · 样本 #2')
    expect(step).toHaveTextContent('1499 → 1500')
    expect(step).toHaveTextContent('1350 → 1200')
    expect(step).not.toHaveTextContent('预期结果与这条规则冲突')
    expect(bound).toHaveTextContent('减少值 ≤ 100')
    expect(bound).toHaveTextContent('违反规则 2 次')
    expect(bound).toHaveTextContent('用例 #1 的预期结果与这条规则冲突。请先确认业务要求。')
    fireEvent.click(screen.getByText('输入文件摘要 · SHA-256'))
    expect(screen.getByText(data.casesSha256)).toBeVisible()
    expect(screen.getByText(data.contract.sha256)).toBeVisible()
    await read(report)
    expect(screen.queryByTestId('comparison-contract')).toBeNull()
    expect(screen.getByText(/本次未检查业务要求/)).toBeVisible()
    expect(screen.getByText('本次检查通过')).toBeVisible()
  })

  it('identifies conflicting expectations by case number without exposing masked data', async () => {
    await i18n.changeLanguage('en')
    renderWithAntd(<ChangeReview />)
    const data = threshold(false)
    data.cases.push({ ...passing, number: 2, beforeCalls: [], afterCalls: [] })
    data.passed = 2
    data.contract.probes[0].rules[0].firstViolation!.conflictingCases = [2, 1]
    choose({ arrayBuffer: async () => bytes(data) })
    const [card] = await screen.findAllByTestId('comparison-rule')
    expect(card).toHaveTextContent('Case expectations (#2 → #1) conflict with this rule.')
    expect(card).toHaveTextContent('Confirm the business requirement first.')
    expect(card).not.toHaveTextContent(/1499|1500|1350|1200|Gold/)
  })

  it('keeps masked findings actionable and distinguishes them from missing evidence', async () => {
    await i18n.changeLanguage('en')
    renderWithAntd(<ChangeReview />)
    const data = threshold(false)
    const probe = data.contract.probes[0]
    const rule = probe.rules[0]
    probe.rules = [rule]
    await read(data)
    const card = screen.getByTestId('comparison-rule')
    expect(card).toHaveTextContent('First counterexample · Sample #2')
    expect(card).toHaveTextContent('--show-values')
    expect(card).not.toHaveTextContent(/1499|1500|1350|1200/)
    data.verdict = 'INCOMPLETE'
    data.contract.status = 'INCOMPLETE'
    rule.violations = 0
    rule.firstViolation = null
    rule.incomplete = 1
    rule.firstIncomplete = { sample: 3, reason: 'MISSING_FIELD' }
    await read(data)
    expect(screen.getByText('Checks incomplete')).toBeVisible()
    expect(screen.getByTestId('comparison-rule')).toHaveTextContent(
      'First incomplete check · Sample #3'
    )
    expect(screen.getByTestId('comparison-rule')).toHaveTextContent('missing from the output')
    expect(screen.queryByText(/First counterexample/)).toBeNull()
  })

  it('surfaces failing rules before successful rules and renders JSON text without interpreting markup', async () => {
    renderWithAntd(<ChangeReview />)
    const data = threshold()
    const probe = data.contract.probes[0]
    const rule = probe.rules[1]
    rule.kind = 'UNCHANGED'
    rule.limit = null
    rule.firstViolation!.after = '"<img src=x>"'
    probe.rules = [
      ...Array.from({ length: 5 }, (_, i) => ({
        ...rule,
        field: 'ok' + i,
        violations: 0,
        firstViolation: null,
      })),
      rule,
    ]
    await read(data)
    const cards = screen.getAllByTestId('comparison-rule')
    expect(cards).toHaveLength(5)
    expect(cards[0]).toHaveTextContent('"<img src=x>"')
    expect(cards[1]).toHaveTextContent('ok0')
    expect(document.querySelector('img')).toBeNull()
  })

  it('separates coverage gaps from passing expectations and knows which side exists', async () => {
    renderWithAntd(<ChangeReview />)
    expect(screen.getByText('./cf compare --demo --json > review.json')).toBeVisible()
    await read({
      ...report,
      calls: [
        { ...report.calls[0], status: 'ADDED', before: null, beforeDigest: null },
        {
          ...report.calls[0],
          nodeId: 'oldPrice',
          status: 'REMOVED',
          after: null,
          afterDigest: null,
        },
      ],
      cases: [{ ...passing, beforeCalls: [], status: 'CHANGED', fields: ['payableCents'] }],
      changed: 1,
      coverageGaps: 1,
      verdict: 'INCOMPLETE',
    })
    expect(screen.getByText('1 / 1')).toBeVisible()
    expect(screen.getByRole('alert')).toHaveTextContent('未通过调用点覆盖检查')
    expect(screen.getByText('用例名和输出值已隐藏')).toBeVisible()
    const [added, removed] = screen.getAllByTestId('comparison-call')
    expect(within(removed).getByRole('button')).toBeDisabled()
    expect(removed).toHaveTextContent('命中 0 例')
    fireEvent.click(within(added).getByRole('button'))
    expect(cases()[0]).toHaveTextContent('无此调用')
    expect(cases()[0]).toHaveTextContent('命中')
    fireEvent.click(button('查看字段差异'))
    expect(screen.getByText('payableCents')).toBeVisible()
    expect(screen.queryByText('无此字段')).not.toBeInTheDocument()
  })

  it('intersects confirmed hits on either side with independent case filters', async () => {
    await i18n.changeLanguage('en')
    renderWithAntd(<ChangeReview />)
    choose({
      arrayBuffer: async () =>
        bytes({
          ...report,
          failed: 2,
          verdict: 'FAIL',
          changed: 1,
          incomplete: 1,
          cases: [
            {
              ...passing,
              afterCalls: [],
              status: 'CHANGED',
              fields: ['total'],
              afterStatus: 'OUTPUT_MISMATCH',
            },
            {
              ...passing,
              number: 2,
              status: 'INCOMPLETE',
              beforeCalls: null,
              beforeStatus: 'EXECUTION_FAILED',
            },
            { ...passing, number: 3, beforeCalls: [], afterCalls: [] },
          ],
        }),
    })
    const site = await screen.findByTestId('comparison-call')
    expect(site).toHaveTextContent('Hits among verified cases · 1 / 2')
    expect(site).toHaveTextContent('Hits among verified cases · 1 / 3')
    expect(site).toHaveTextContent('Unverified paths · 1')
    fireEvent.click(button('Show matching cases'))
    expect(cases()).toHaveLength(2)
    expect(cases()[0]).toHaveTextContent('Not hit')
    expect(cases()[1]).toHaveTextContent('Unverified')
    expect(screen.getByText(/does not prove/)).toBeVisible()
    fireEvent.click(button('Unexpected results'))
    expect(cases()).toHaveLength(1)
    expect(cases()[0]).toHaveTextContent('Output mismatch')
    fireEvent.click(button('Unverified'))
    expect(cases()).toHaveLength(1)
    expect(cases()[0]).toHaveTextContent('Execution failed')
    fireEvent.click(button('Clear call filter'))
    expect(cases()).toHaveLength(3)
    fireEvent.click(button('Changed outputs'))
    expect(cases()[0]).toHaveTextContent('#1')
  })

  it('keeps call indices stable across paginated search and gap filtering', async () => {
    renderWithAntd(<ChangeReview />)
    await read({
      ...report,
      calls: Array.from({ length: 64 }, (_, i) => ({ ...report.calls[0], nodeId: `call-${i}` })),
      coverageGaps: 63,
      verdict: 'INCOMPLETE',
      cases: [{ ...passing, beforeCalls: [63], afterCalls: [63] }],
    })
    expect(screen.getAllByTestId('comparison-call')).toHaveLength(5)
    expect(screen.queryByRole('combobox')).toBeNull()
    fireEvent.change(screen.getByRole('textbox'), { target: { value: 'call-63' } })
    fireEvent.click(screen.getByRole('checkbox'))
    expect(screen.queryByTestId('comparison-call')).toBeNull()
    fireEvent.click(screen.getByRole('checkbox'))
    fireEvent.click(button('查看相关用例'))
    expect(within(cases()[0]).getAllByText('命中')).toHaveLength(2)
  })

  it('preserves exact JSON, escapes markup and distinguishes an absent field from null', async () => {
    renderWithAntd(<ChangeReview />)
    const value = '123456789012345678901234567890'
    const name = '<img src="external">'
    await read({
      ...report,
      showValues: true,
      changed: 1,
      cases: [
        {
          ...passing,
          name,
          status: 'CHANGED',
          fields: ['id', 'route'],
          before: { id: value },
          after: { id: '2', route: 'null' },
        },
      ],
    })
    expect(screen.getByText(name)).toBeVisible()
    expect(document.querySelector('img')).toBeNull()
    expect(screen.queryByText(value)).toBeNull()
    fireEvent.click(button('查看字段差异'))
    expect(screen.getByText(value)).toBeVisible()
    expect(screen.getByText('null')).toBeVisible()
    expect(screen.getByText('无此字段')).toBeVisible()
  })

  it('keeps the last complete report on picker cancel and discards stale reads and filters', async () => {
    renderWithAntd(<ChangeReview />)
    let finish!: (data: ArrayBuffer) => void
    choose({
      arrayBuffer: () =>
        new Promise((resolve) => {
          finish = resolve
        }),
    })
    expect(screen.getByRole('status')).toBeVisible()
    await read(report)
    fireEvent.click(button('查看相关用例'))
    choose()
    expect(button('清除调用点筛选')).toBeVisible()
    await act(async () => finish(bytes({ ...report, code: 'old' })))
    expect(screen.queryByText('old')).toBeNull()
    await read({ ...report, code: 'replacement' })
    expect(screen.getByText('replacement')).toBeVisible()
    expect(screen.queryByText('清除调用点筛选')).toBeNull()
  })

  it('rejects oversized or malformed files without retaining previous data or leaking details', async () => {
    renderWithAntd(<ChangeReview />)
    await read(report)
    const arrayBuffer = vi.fn()
    choose({ size: 5 * 1024 * 1024 + 1, arrayBuffer })
    expect(await screen.findByRole('alert')).toHaveTextContent('报告超过 5 MiB')
    expect(arrayBuffer).not.toHaveBeenCalled()
    expect(screen.queryByText('order.quote')).toBeNull()
    choose({ arrayBuffer: async () => bytes({ code: 'sensitive' }) })
    expect(await screen.findByRole('alert')).toHaveTextContent('./cf compare --json')
    expect(screen.queryByText(/sensitive/)).toBeNull()
  })
})
