import { act, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { ConfigProvider } from 'antd'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import {
  getPublishedProcessVersion,
  type PublishedProcessVersionDetail,
} from '@/operate/api/publishedVersions'
import { isOperateMockMode } from '@/shared/config/buildConfig'
import i18n from '@/shared/i18n'
import { formatDateTime } from '@/shared/i18n/dateTime'

import { PublishedVersionReviewButton } from '../PublishedVersionReview'

vi.mock('@/operate/api/publishedVersions', () => ({ getPublishedProcessVersion: vi.fn() }))
vi.mock('@/shared/config/buildConfig', () => ({ isOperateMockMode: vi.fn() }))
vi.mock('@/shared/processes/presentation/FlowPreview', () => ({
  FlowPreview: ({ xml }: { xml: string }) => (
    <output data-testid="published-topology-source">{xml}</output>
  ),
}))

const artifact: PublishedProcessVersionDetail = {
  processCode: 'order.flow',
  version: 'v1',
  modelType: 'TBBPM',
  xmlContent: '<bpm code="order.flow" name="Published V1"/>',
  artifactDigest: 'a'.repeat(64),
  createdAt: '2026-09-07T00:00:00Z',
  publishedBy: 'author',
  sourceRevision: 'draft-revision-1',
  callBindings: [
    { callSiteId: 'payment', namespace: 'default', processCode: 'payment.flow', version: 'v7' },
  ],
}

function button(key: string) {
  return screen.getByRole('button', { name: new RegExp(i18n.t(key).split('').join('\\s*')) })
}
function panel(version = 'v1') {
  return (
    <ConfigProvider theme={{ token: { motion: false } }}>
      <PublishedVersionReviewButton processCode="order.flow" version={version} />
    </ConfigProvider>
  )
}

describe('published artifact review', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    vi.mocked(isOperateMockMode).mockReturnValue(false)
  })

  it('shows the exact source, provenance and pinned calls before execution', async () => {
    vi.mocked(getPublishedProcessVersion).mockResolvedValue(artifact)
    render(panel())
    expect(getPublishedProcessVersion).not.toHaveBeenCalled()
    fireEvent.click(button('publishedVersion.review'))
    const source = await screen.findByLabelText(i18n.t('publishedVersion.source'))
    await waitFor(() => expect(source).toHaveTextContent(artifact.xmlContent))
    expect(screen.getByTestId('published-topology-source')).toHaveTextContent(artifact.xmlContent)
    await waitFor(() => expect(screen.getByText(artifact.artifactDigest)).toBeVisible())
    expect(screen.getByText('draft-revision-1')).toBeVisible()
    expect(screen.getByText(formatDateTime(artifact.createdAt), { exact: true })).toBeVisible()
    expect(screen.queryByText(artifact.createdAt, { exact: true })).not.toBeInTheDocument()
    expect(screen.getByText(/default\/payment.flow@v7/)).toBeVisible()
    expect(getPublishedProcessVersion).toHaveBeenCalledExactlyOnceWith('order.flow', 'v1')
  })

  it('shows the original publication timestamp when local formatting is unavailable', async () => {
    const createdAt = '+292278994-08-17T07:12:55.807Z'
    vi.mocked(getPublishedProcessVersion).mockResolvedValue({ ...artifact, createdAt })
    render(panel())
    fireEvent.click(button('publishedVersion.review'))
    const timestamp = await screen.findByText(createdAt, { exact: true })
    await waitFor(() => expect(timestamp).toBeVisible())
    expect(screen.getByLabelText(i18n.t('publishedVersion.source'))).toHaveTextContent(
      artifact.xmlContent
    )
  })

  it('never replaces the selected version with a late previous response', async () => {
    let finishOld!: (detail: PublishedProcessVersionDetail) => void
    vi.mocked(getPublishedProcessVersion).mockImplementation(async (_code, version) =>
      version === 'v1'
        ? new Promise((resolve) => {
            finishOld = resolve
          })
        : { ...artifact, version: 'v2', xmlContent: '<bpm code="order.flow" name="Published V2"/>' }
    )
    const { rerender } = render(panel())
    fireEvent.click(button('publishedVersion.review'))
    await waitFor(() => expect(getPublishedProcessVersion).toHaveBeenCalledWith('order.flow', 'v1'))
    rerender(panel('v2'))
    const source = await screen.findByLabelText(i18n.t('publishedVersion.source'))
    expect(source).toHaveTextContent('Published V2')
    await act(async () => {
      finishOld(artifact)
    })
    expect(source).toHaveTextContent('Published V2')
    expect(source).not.toHaveTextContent('Published V1')
  })

  it('keeps a failed read explicit and retries the same exact version', async () => {
    vi.mocked(getPublishedProcessVersion)
      .mockRejectedValueOnce(new Error('offline'))
      .mockResolvedValue(artifact)
    render(panel())
    fireEvent.click(button('publishedVersion.review'))
    const error = await screen.findByText(i18n.t('publishedVersion.unavailable'))
    await waitFor(() => expect(error).toBeVisible())
    expect(screen.queryByLabelText(i18n.t('publishedVersion.source'))).not.toBeInTheDocument()
    fireEvent.click(button('common.retry'))
    expect(await screen.findByLabelText(i18n.t('publishedVersion.source'))).toHaveTextContent(
      artifact.xmlContent
    )
    expect(getPublishedProcessVersion).toHaveBeenCalledTimes(2)
  })

  it('does not offer current draft data as an immutable demo version', () => {
    vi.mocked(isOperateMockMode).mockReturnValue(true)
    render(panel())
    expect(button('publishedVersion.review')).toBeDisabled()
    expect(button('publishedVersion.review')).toHaveAttribute(
      'title',
      i18n.t('publishedVersion.demoUnavailable')
    )
    expect(getPublishedProcessVersion).not.toHaveBeenCalled()
  })
})
