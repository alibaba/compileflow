import { act, fireEvent, render, screen, waitFor } from '@testing-library/react'
import type { MessageInstance } from 'antd/es/message/interface'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import {
  executePreview,
  getExecutionCapabilities,
  type ExecutionCapabilities,
} from '@/shared/api/execution'
import { isOperateMockMode } from '@/shared/config/buildConfig'
import type { PreviewExecutionDocument } from '@/shared/contracts/executionContract'

import { EngineDebugSection } from '../EngineDebugSection'

vi.mock('@/shared/api/execution', () => ({
  executePreview: vi.fn(),
  getExecutionCapabilities: vi.fn(),
}))

vi.mock('@/shared/config/buildConfig', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/shared/config/buildConfig')>()),
  isOperateMockMode: vi.fn(),
}))

const capabilities: ExecutionCapabilities = {
  target: 'PROCESS',
  environment: 'PREVIEW',
  previewEnabled: true,
  admissionEnabled: true,
  resultsEnabled: false,
  operatorEnabled: false,
  routeCompletion: 'LOCAL_EXECUTABLE',
}

const message = {
  error: vi.fn(),
  success: vi.fn(),
  warning: vi.fn(),
} as unknown as MessageInstance

vi.mock('antd', async (importOriginal) => {
  const actual = await importOriginal<typeof import('antd')>()
  return {
    ...actual,
    App: {
      ...actual.App,
      useApp: () => ({ message }),
    },
  }
})

function deferred<T>() {
  let resolve!: (value: T) => void
  const promise = new Promise<T>((resolvePromise) => {
    resolve = resolvePromise
  })
  return { promise, resolve }
}

const success: PreviewExecutionDocument = {
  success: true,
  message: 'old result',
  traceId: 'trace-1',
  invocationId: 'invocation-1',
  processCode: 'first-flow',
  durationMs: 1,
  routing: { namespace: 'default' },
  json: '{"success":true,"message":"old result","traceId":"trace-1","invocationId":"invocation-1","processCode":"first-flow","durationMs":1,"routing":{"namespace":"default"}}',
}

describe('EngineDebugSection request lifecycle', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    vi.mocked(getExecutionCapabilities).mockResolvedValue(capabilities)
    vi.mocked(isOperateMockMode).mockReturnValue(false)
  })

  it('prevents duplicate execution and ignores a result for a replaced draft', async () => {
    const request = deferred<PreviewExecutionDocument>()
    vi.mocked(executePreview).mockReturnValue(request.promise)
    const { rerender } = render(
      <EngineDebugSection
        processCode="first-flow"
        modelType="BPMN"
        flowXml="<first />"
        paramsJson="{}"
        onParamsJsonChange={vi.fn()}
      />
    )
    const run = await screen.findByRole('button', { name: /在服务器运行草稿/ })
    await waitFor(() => expect(run).toBeEnabled())

    fireEvent.click(run)
    fireEvent.click(run)
    expect(executePreview).toHaveBeenCalledOnce()

    rerender(
      <EngineDebugSection
        processCode="second-flow"
        modelType="BPMN"
        flowXml="<second />"
        paramsJson="{}"
        onParamsJsonChange={vi.fn()}
      />
    )
    request.resolve(success)

    await waitFor(() => expect(screen.queryByText('old result')).not.toBeInTheDocument())
    expect(message.success).not.toHaveBeenCalled()
  })

  it('does not publish a late preview success after the debug section unmounts', async () => {
    const request = deferred<PreviewExecutionDocument>()
    vi.mocked(executePreview).mockReturnValue(request.promise)
    const { unmount } = render(
      <EngineDebugSection
        processCode="first-flow"
        modelType="BPMN"
        flowXml="<first />"
        paramsJson="{}"
        onParamsJsonChange={vi.fn()}
      />
    )
    const run = await screen.findByRole('button', { name: /在服务器运行草稿/ })
    await waitFor(() => expect(run).toBeEnabled())
    fireEvent.click(run)
    expect(executePreview).toHaveBeenCalledOnce()
    unmount()
    await act(async () => {
      request.resolve(success)
      await request.promise
    })
    expect(message.success).not.toHaveBeenCalled()
  })

  it('distinguishes a reached trigger entry from ordinary completion', async () => {
    const reachedTrigger = { nodeId: 'approval' }
    vi.mocked(executePreview).mockResolvedValue({
      ...success,
      reachedTrigger,
      json: JSON.stringify({ ...success, reachedTrigger }),
    })
    render(
      <EngineDebugSection
        processCode="first-flow"
        modelType="BPMN"
        flowXml="<first />"
        paramsJson="{}"
        onParamsJsonChange={vi.fn()}
      />
    )
    const run = await screen.findByRole('button', { name: /在服务器运行草稿/ })
    await waitFor(() => expect(run).toBeEnabled())
    fireEvent.click(run)
    await waitFor(() => expect(message.success).toHaveBeenCalledWith('本次调用已到达触发入口'))
    expect(screen.getByText('本次调用已到达触发入口')).toBeInTheDocument()
  })

  it('uses the capability response to display and refresh preview permission', async () => {
    vi.mocked(getExecutionCapabilities)
      .mockResolvedValueOnce({ ...capabilities, previewEnabled: false })
      .mockResolvedValueOnce(capabilities)
    render(
      <EngineDebugSection
        processCode="first-flow"
        modelType="BPMN"
        flowXml="<first />"
        paramsJson="{}"
        onParamsJsonChange={vi.fn()}
      />
    )

    const run = await screen.findByRole('button', { name: /在服务器运行草稿/ })
    expect(run).toBeDisabled()
    expect(screen.getByText('预览已禁用')).toBeInTheDocument()
    expect(getExecutionCapabilities).toHaveBeenCalledTimes(1)

    fireEvent.click(screen.getByRole('button', { name: '刷新执行能力' }))

    await waitFor(() => expect(run).toBeEnabled())
    expect(screen.getByText('预览已启用')).toBeInTheDocument()
    expect(getExecutionCapabilities).toHaveBeenCalledTimes(2)
    expect(executePreview).not.toHaveBeenCalled()
  })

  it('identifies mock preview from the configuration that selects the gateway', async () => {
    vi.mocked(isOperateMockMode).mockReturnValue(true)
    render(
      <EngineDebugSection
        processCode="first-flow"
        modelType="BPMN"
        flowXml="<first />"
        paramsJson="{}"
        onParamsJsonChange={vi.fn()}
      />
    )

    expect(
      await screen.findByText(
        '当前连接开发模拟服务。预览返回模拟结果，不会执行草稿中的脚本、类方法动作或 Bean。'
      )
    ).toBeInTheDocument()
    expect(screen.queryByText(/此操作会在 Workbench Server 上执行当前草稿/)).not.toBeInTheDocument()
    expect(getExecutionCapabilities).toHaveBeenCalledTimes(1)
  })

  it('keeps execution unavailable when capabilities cannot be loaded', async () => {
    vi.mocked(getExecutionCapabilities).mockRejectedValueOnce(new Error('capabilities unavailable'))
    render(
      <EngineDebugSection
        processCode="first-flow"
        modelType="BPMN"
        flowXml="<first />"
        paramsJson="{}"
        onParamsJsonChange={vi.fn()}
      />
    )

    expect(await screen.findByText('capabilities unavailable')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /在服务器运行草稿/ })).not.toBeInTheDocument()
    expect(executePreview).not.toHaveBeenCalled()
  })
})
