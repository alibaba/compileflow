import { fireEvent, render, screen, waitFor } from '@testing-library/react'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it, vi } from 'vitest'

import { startDurablePreview } from '@/shared/api/durable'
import type { ExecutionCapabilities } from '@/shared/api/execution'

import { DurablePreviewSection } from '../DurablePreviewSection'

vi.mock('@/shared/api/durable', () => ({ startDurablePreview: vi.fn() }))
const capabilities: ExecutionCapabilities = {
  target: 'DURABLE',
  environment: 'PREVIEW',
  admissionEnabled: true,
  previewEnabled: true,
  resultsEnabled: false,
  operatorEnabled: false,
  routeCompletion: 'AUTHORITY_VISIBLE',
}

describe('Durable preview identity', () => {
  it('preserves raw JSON while retaining an ambiguous Run ID and blocking duplicate starts', async () => {
    const paramsJson = '{"negativeZero":-0.0,"amount":1.00,"largeInteger":9007199254740993}'
    let reject!: (error: Error) => void
    vi.mocked(startDurablePreview).mockImplementation(
      () =>
        new Promise((_resolve, rejected) => {
          reject = rejected
        })
    )
    render(
      <MemoryRouter>
        <DurablePreviewSection
          capabilities={capabilities}
          processCode="order"
          modelType="TBBPM"
          flowXml="<bpm/>"
          paramsJson={paramsJson}
          onParamsJsonChange={vi.fn()}
        />
      </MemoryRouter>
    )
    const button = screen.getByRole('button', { name: '创建预览 Run' })
    fireEvent.click(button)
    fireEvent.click(button)
    expect(startDurablePreview).toHaveBeenCalledOnce()
    const id = vi.mocked(startDurablePreview).mock.calls[0]![0].runId
    expect(startDurablePreview).toHaveBeenCalledWith({
      runId: id,
      code: 'order',
      modelType: 'TBBPM',
      xml: '<bpm/>',
      paramsJson,
    })
    expect(screen.getByRole('link', { name: id })).toHaveAttribute(
      'href',
      expect.stringContaining(id)
    )
    reject(new Error('response lost'))
    await waitFor(() => expect(screen.getByText('response lost')).toBeInTheDocument())
    expect(button).toBeDisabled()
    expect(startDurablePreview).toHaveBeenCalledOnce()
  })
  it('does not submit draft Runs to a production host', () => {
    vi.mocked(startDurablePreview).mockClear()
    render(
      <MemoryRouter>
        <DurablePreviewSection
          capabilities={{ ...capabilities, environment: 'PRODUCTION', previewEnabled: false }}
          processCode="order"
          modelType="TBBPM"
          flowXml="<bpm/>"
          paramsJson="{}"
          onParamsJsonChange={vi.fn()}
        />
      </MemoryRouter>
    )
    expect(screen.getByRole('button', { name: '创建预览 Run' })).toBeDisabled()
    expect(startDurablePreview).not.toHaveBeenCalled()
  })

  it('explains why an enabled preview environment cannot start a new Run', () => {
    render(
      <MemoryRouter>
        <DurablePreviewSection
          capabilities={{ ...capabilities, admissionEnabled: false }}
          processCode="order"
          modelType="TBBPM"
          flowXml="<bpm/>"
          paramsJson="{}"
          onParamsJsonChange={vi.fn()}
        />
      </MemoryRouter>
    )
    expect(screen.getByRole('button', { name: '创建预览 Run' })).toBeDisabled()
    expect(screen.getByText('当前预览服务器暂停接收新的 Run。')).toBeInTheDocument()
  })
})
