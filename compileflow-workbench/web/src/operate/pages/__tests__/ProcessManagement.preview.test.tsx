import { act, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { App } from 'antd'
import { createMemoryRouter, RouterProvider } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import type { PublicationPreview } from '@/operate/api/publishedVersions'
import apiClient from '@/shared/api/client'
import { isOperateMockMode } from '@/shared/config/buildConfig'
import type { ProcessSummary } from '@/shared/contracts'
import i18n from '@/shared/i18n'
import { renderWithAntd } from '@/test/renderWithAntd'

import ProcessManagement from '../ProcessManagement'
import { previewFailureFor } from '../PublicationDiagnostics'

vi.mock('@/shared/api/client', () => ({ default: { get: vi.fn(), post: vi.fn() } }))
vi.mock('@/shared/config/buildConfig', async (original) => ({
  ...(await original<typeof import('@/shared/config/buildConfig')>()),
  isOperateMockMode: vi.fn(),
}))
vi.mock('@/shared/hooks/useExecutionCapabilities', () => ({
  useExecutionCapabilities: () => ({ capabilities: { target: 'PROCESS' } }),
}))

const draft: ProcessSummary = {
  code: 'quote.flow',
  name: 'Order quote',
  type: 'TBBPM',
  revision: '00000000-0000-4000-8000-000000000001',
  createdAt: '2026-12-10T00:00:00Z',
  updatedAt: '2026-12-11T00:00:00Z',
  createdBy: 'author',
  tags: [],
}
const nextDraft = { ...draft, revision: draft.revision.replace(/1$/, '2') }
const preview: PublicationPreview = {
  processCode: draft.code,
  revision: draft.revision,
  version: 'v1',
  alreadyPublished: false,
  artifactDigest: 'd'.repeat(64),
  callBindings: [
    { callSiteId: 'price', namespace: 'default', processCode: 'pricing', version: 'v7' },
  ],
}
const problem = (status: number, code: string, fields = {}) => ({
  isAxiosError: true,
  response: { status, data: { code, ...fields } },
})
const identity = { processCode: draft.code, revision: draft.revision, nodeId: 'price' }
const list = (row: ProcessSummary) => ({ data: [row], page: 1, pageSize: 10, total: 1 })

function renderList() {
  const router = createMemoryRouter(
    [
      { path: '/processes', element: <ProcessManagement /> },
      { path: '*', element: <p>Designer</p> },
    ],
    { initialEntries: ['/processes'] }
  )
  renderWithAntd(
    <App>
      <RouterProvider router={router} />
    </App>
  )
  return router
}
async function choose(label = 'publicationCheck.title') {
  fireEvent.click(
    await screen.findByRole('button', { name: i18n.t('common.more') + ': ' + draft.name })
  )
  fireEvent.click(await screen.findByRole('menuitem', { name: new RegExp(i18n.t(label) + '$') }))
  if (label === 'publicationCheck.title') {
    await waitFor(() => expect(screen.getByRole('dialog')).toBeVisible())
  }
}
const post = vi.mocked(apiClient.post)

describe('publication check in the draft menu', () => {
  beforeEach(async () => {
    vi.resetAllMocks()
    vi.mocked(isOperateMockMode).mockReturnValue(false)
    vi.mocked(apiClient.get).mockResolvedValue(list(draft))
    await i18n.changeLanguage('en')
  })

  it.each(['zh', 'en'])(
    'reviews a draft in %s without publishing and preserves the projection retry',
    async (lang) => {
      await i18n.changeLanguage(lang)
      post
        .mockResolvedValueOnce(preview)
        .mockRejectedValueOnce(
          problem(503, 'ARTIFACT_PROJECTION_FAILED', { commitOutcome: 'COMMITTED' })
        )
        .mockResolvedValueOnce({ ...preview, alreadyPublished: true, callBindings: [] })
        .mockResolvedValueOnce({ processCode: draft.code, version: preview.version })
      renderList()
      await choose()
      const dialog = within(await screen.findByRole('dialog'))
      expect(await dialog.findByText(preview.artifactDigest)).toBeVisible()
      for (const value of [
        draft.revision,
        preview.version,
        'price',
        i18n.t('publicationCheck.readOnly'),
        i18n.t('publicationCheck.readiness'),
      ])
        expect(dialog.getByText(value)).toBeVisible()
      expect(dialog.getByText(/default\/pricing@v7/)).toBeVisible()
      expect(post).toHaveBeenCalledOnce()
      expect(post.mock.calls[0][0]).toBe('/api/processes/quote.flow/publication-preview')
      expect(
        dialog.queryByRole('button', { name: i18n.t('process.publish') })
      ).not.toBeInTheDocument()
      fireEvent.click(dialog.getByText(i18n.t('publicationCheck.back')))
      await choose('process.publish')
      expect(await screen.findByText(i18n.t('process.projectionRetry'))).toBeVisible()
      await choose()
      const replay = within(await screen.findByRole('dialog'))
      expect(await replay.findByText(i18n.t('publicationCheck.existing'))).toBeVisible()
      expect(replay.getByText(i18n.t('publicationCheck.noBindings'))).toBeVisible()
      expect(replay.queryByText(i18n.t('publicationCheck.passed'))).not.toBeInTheDocument()
      fireEvent.click(replay.getByText(i18n.t('publicationCheck.back')))
      expect(screen.getByText(i18n.t('process.projectionRetry'))).toBeVisible()
      await choose('process.publish')
      await waitFor(() =>
        expect(screen.queryByText(i18n.t('process.projectionRetry'))).not.toBeInTheDocument()
      )
      expect(post.mock.calls.map(([url]) => url.split('/').pop())).toEqual([
        'publication-preview',
        'publish',
        'publication-preview',
        'publish',
      ])
      const headers = post.mock.calls[0][2]?.headers
      expect(headers?.['Idempotency-Key']).toMatch(/\S+/)
      for (const [, body, config] of post.mock.calls) {
        expect(body).toEqual({ expectedRevision: draft.revision })
        expect(config?.headers).toEqual(headers)
      }
    }
  )

  it('discards a late preview after dismissal and refreshes to a new revision and key', async () => {
    let finish!: (result: PublicationPreview) => void
    const pending = new Promise<PublicationPreview>((resolve) => {
      finish = resolve
    })
    vi.mocked(apiClient.get).mockResolvedValueOnce(list(draft)).mockResolvedValue(list(nextDraft))
    post
      .mockReturnValueOnce(pending)
      .mockRejectedValueOnce(problem(409, 'PROCESS_REVISION_CONFLICT'))
      .mockResolvedValueOnce({ ...preview, revision: nextDraft.revision, version: 'v2' })
    renderList()
    await choose()
    const first = within(await screen.findByRole('dialog'))
    expect(first.getByRole('status')).toHaveTextContent(i18n.t('publicationCheck.pending'))
    fireEvent.click(first.getByText(i18n.t('publicationCheck.back')))
    expect(post.mock.calls[0][2]?.signal?.aborted).toBe(true)
    await choose()
    expect(await screen.findByText(i18n.t('publicationCheck.stale'))).toBeVisible()
    fireEvent.click(screen.getByText(i18n.t('publicationCheck.reload')))
    await waitFor(() => expect(apiClient.get).toHaveBeenCalledTimes(2))
    await choose()
    const current = within(await screen.findByRole('dialog'))
    expect(await current.findByText('v2')).toBeVisible()
    await act(async () => finish(preview))
    expect(current.queryByText('v1')).not.toBeInTheDocument()
    expect(current.getByText(nextDraft.revision)).toBeVisible()
    expect(post.mock.calls[1][2]?.headers).toEqual(post.mock.calls[0][2]?.headers)
    expect(post.mock.calls[2][2]?.headers).not.toEqual(post.mock.calls[0][2]?.headers)
    expect(post.mock.calls[2][1]).toEqual({ expectedRevision: nextDraft.revision })
  })

  it('locates the rejected call in the designer with the checked revision only', async () => {
    const code = 'PUBLICATION_DEPENDENCY_NOT_FOUND'
    post.mockRejectedValueOnce(
      problem(422, code, {
        ...identity,
        dependencyCode: 'pricing',
        dependencyVersion: 'v9',
        detail: 'private message',
      })
    )
    const router = renderList()
    await choose()
    const dialog = within(await screen.findByRole('dialog'))
    expect(await dialog.findByText(/pricing@v9/)).toBeVisible()
    expect(dialog.queryByText(/private message/)).not.toBeInTheDocument()
    fireEvent.click(dialog.getByText(i18n.t('process.preflightLocate', { nodeId: 'price' })))
    await screen.findByText('Designer')
    expect(router.state.location.state).toEqual({
      publicationDiagnostic: { ...identity, problemCode: code },
    })
    expect(post).toHaveBeenCalledOnce()
  })

  it('drops a pending check when the list is replaced, even if a late response rejects', async () => {
    let reject!: (failure: unknown) => void
    post.mockReturnValueOnce(
      new Promise((_resolve, fail) => {
        reject = fail
      })
    )
    vi.mocked(apiClient.get)
      .mockResolvedValueOnce(list(draft))
      .mockResolvedValue(list({ ...nextDraft, code: 'other.quote', name: 'Another draft' }))
    const router = renderList()
    await choose()
    await act(() => router.navigate('/processes?type=BPMN'))
    await screen.findByText('other.quote')
    expect(post.mock.calls[0][2]?.signal?.aborted).toBe(true)
    await act(async () => reject(problem(422, 'PUBLICATION_EXACT_VERSION_REQUIRED', identity)))
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
    expect(screen.queryByText(i18n.t('publicationCheck.exactVersion'))).not.toBeInTheDocument()
  })

  it('hides publication checks in demo mode', async () => {
    vi.mocked(isOperateMockMode).mockReturnValue(true)
    renderList()
    fireEvent.click((await screen.findAllByRole('button', { name: /^More:/ }))[0])
    await screen.findByRole('menuitem', { name: /Publish$/ })
    expect(screen.queryByText(i18n.t('publicationCheck.title'))).not.toBeInTheDocument()
    expect(post).not.toHaveBeenCalled()
  })
})

describe('publication check diagnostics', () => {
  it.each([
    problem(501, 'PUBLICATION_PREVIEW_UNAVAILABLE'),
    problem(404, 'NOT_FOUND'),
    problem(422, 'PUBLICATION_EXACT_VERSION_REQUIRED', {
      ...identity,
      revision: nextDraft.revision,
    }),
    problem(422, 'PUBLICATION_DEPENDENCY_NOT_FOUND', { ...identity, processCode: 'other' }),
    problem(422, 'PUBLICATION_EXACT_VERSION_REQUIRED', { ...identity, nodeId: 'bad name' }),
    problem(422, 'PROCESS_PREFLIGHT_FAILED', {
      preflight: { code: 'other', overallStatus: 'FAIL' },
    }),
  ])('does not manufacture locations for unverified errors', (error) => {
    const result = previewFailureFor(error, draft.code, draft.revision, i18n.t.bind(i18n))
    expect(result.locations ?? []).toEqual([])
    if (error.response.status === 501)
      expect(result.messages).toEqual([i18n.t('publicationCheck.unsupported')])
  })

  it('reuses preflight locations and explains why classpath calls cannot be published', () => {
    const exact = problem(422, 'PUBLICATION_EXACT_VERSION_REQUIRED', identity)
    const t = i18n.t.bind(i18n)
    expect(previewFailureFor(exact, draft.code, draft.revision, t)).toMatchObject({
      messages: [t('publicationCheck.exactVersion')],
      locations: [{ ...identity, problemCode: 'PUBLICATION_EXACT_VERSION_REQUIRED' }],
    })
    const failed = problem(422, 'PROCESS_PREFLIGHT_FAILED', {
      preflight: {
        code: draft.code,
        overallStatus: 'FAIL',
        items: [
          {
            status: 'FAIL',
            diagnostic: { problemCode: 'CF_TEST', nodeId: 'price', safeMessage: 'Check the call.' },
          },
        ],
      },
    })
    expect(previewFailureFor(failed, draft.code, draft.revision, t).locations).toEqual([
      { ...identity, problemCode: 'CF_TEST' },
    ])
  })
})
