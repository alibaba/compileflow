import { act, fireEvent, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import type { ReactNode } from 'react'
import { Provider } from 'react-redux'
import { vi } from 'vitest'

import { store } from '@/app/store'
import { getExample } from '@/shared/api/examples'
import type { ExecutionCapabilities } from '@/shared/api/execution'
import type { Example } from '@/shared/contracts'
import { renderWithApp } from '@/test/renderWithApp'

import ExampleDetail from '../ExampleDetail'

const executePreviewMock = vi.fn()
const getExecutionCapabilitiesMock = vi.fn()
const startDurablePreviewMock = vi.fn()
const processCapabilities: ExecutionCapabilities = {
  target: 'PROCESS',
  environment: 'PRODUCTION',
  admissionEnabled: true,
  previewEnabled: true,
  resultsEnabled: true,
  operatorEnabled: false,
  routeCompletion: 'LOCAL_EXECUTABLE',
}
const durableCapabilities: ExecutionCapabilities = {
  ...processCapabilities,
  target: 'DURABLE',
  environment: 'PREVIEW',
  routeCompletion: 'AUTHORITY_VISIBLE',
}
const useParamsMock = vi.fn()
const navigateMock = vi.fn()
let translationLanguage = 'en'
let useFallbackTranslation = false

vi.mock('react-i18next', () => ({
  useTranslation: () => ({
    i18n: { language: translationLanguage, resolvedLanguage: translationLanguage },
    t: (key: string, options?: Record<string, unknown>) => {
      if (useFallbackTranslation && key === 'exampleContent.example-1.name') return '中文示例'
      if (translationLanguage === 'zh' && key === 'error.exampleNotFound') return '找不到此示例'
      if (options?.type) return `${key}:${String(options.type)}`
      if (options?.error) return `${key}:${String(options.error)}`
      return key
    },
  }),
}))

vi.mock('react-router-dom', () => ({
  useParams: () => useParamsMock(),
  useLocation: () => ({ state: null }),
  useNavigate: () => navigateMock,
  Link: ({ children, to }: { children: ReactNode; to: string }) => <a href={to}>{children}</a>,
}))

vi.mock('@/shared/api/examples', () => ({
  getExample: vi.fn(async (id: string) => ({
    id,
    name: 'Example Process',
    description: 'Example description',
    category: 'basics',
    duration: '5m',
    difficulty: 3,
    level: 0,
    tags: ['demo'],
    modelType: 'BPMN',
    code: '<definitions/>',
    overview: 'Overview',
    documentation: 'Docs',
  })),
  getAllExamples: vi.fn(async () => [
    {
      id: 'example-1',
      name: 'Example Process',
      description: 'Example description',
      category: 'basics',
      duration: '5m',
      difficulty: 3,
      level: 0,
      tags: ['demo'],
      modelType: 'BPMN',
      code: '<definitions/>',
      overview: 'Overview',
      documentation: 'Docs',
    },
  ]),
}))

vi.mock('@/shared/api/execution', () => ({
  executePreview: (...args: unknown[]) => executePreviewMock(...args),
  getExecutionCapabilities: () => getExecutionCapabilitiesMock(),
}))

vi.mock('@/shared/api/durable', () => ({
  startDurablePreview: (...args: unknown[]) => startDurablePreviewMock(...args),
}))

vi.mock('@/shared/components/CodeBlock', () => ({
  default: ({ code, filename }: { code: string; filename: string }) => (
    <pre data-filename={filename}>{code}</pre>
  ),
}))

vi.mock('@/shared/components/ExampleNavigation', () => ({
  default: () => <div>Example Navigation</div>,
}))

vi.mock('@/learn/components/ExampleActions', () => ({
  default: () => <div>Example Actions</div>,
}))

vi.mock('@/shared/components/MarkdownRenderer', () => ({
  default: ({ content }: { content: string }) => <div>{content}</div>,
}))

vi.mock('@/learn/components/RelatedExamples', () => ({
  default: () => <div>Related Examples</div>,
}))

vi.mock('@/shared/components/skeletons/ExampleDetailSkeleton', () => ({
  default: () => <div>Loading...</div>,
}))

vi.mock('@/shared/components/TableOfContents', () => ({
  default: () => <div>Table Of Contents</div>,
}))

vi.mock('@/learn/hooks/useLearningProgress', () => ({
  useLearningProgress: () => ({}),
}))

vi.mock('@/learn/components/LearningProgressCard', () => ({
  LearningProgressCard: () => <div>Learning Progress Card</div>,
}))

vi.mock('@/shared/navigation/routes', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/shared/navigation/routes')>()
  return {
    ...actual,
    buildDesignerRoute: vi.fn(() => '/build/designer'),
    createLearnExampleDetailPath: vi.fn((id: string) => `/learn/examples/${id}`),
    createLearnExamplesPath: vi.fn(() => '/learn/examples'),
  }
})

function renderDetail() {
  return render(
    renderWithApp(
      <Provider store={store}>
        <ExampleDetail />
      </Provider>
    )
  )
}

function fixtureExample(id: string, code = '<definitions/>'): Example {
  return {
    id,
    name: `Example ${id}`,
    description: 'Example description',
    category: 'basics',
    duration: '5 minutes',
    difficulty: 1,
    level: 0,
    tags: [],
    modelType: 'BPMN',
    code,
    overview: '',
    documentation: '',
    explanation: '',
    keyConcepts: [],
    nextSteps: '',
    whatYouWillLearn: [],
  }
}

describe('ExampleDetail execution integration', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    translationLanguage = 'en'
    useFallbackTranslation = false
    useParamsMock.mockReturnValue({ id: 'example-1' })
    getExecutionCapabilitiesMock.mockReset().mockResolvedValue(processCapabilities)
    startDurablePreviewMock.mockReset().mockResolvedValue(undefined)
    executePreviewMock.mockResolvedValue({
      success: true,
      message: 'Draft preview completed (mock)',
      json: JSON.stringify(
        {
          success: true,
          message: 'Draft preview completed (mock)',
          traceId: 'trace-1',
          invocationId: 'invocation-1',
          processCode: 'example-1',
          durationMs: 1,
          routing: { namespace: 'default' },
          result: { output: 'done' },
        },
        null,
        2
      ),
    })
  })

  it('executes examples through the shared execution API', async () => {
    const user = userEvent.setup()

    render(
      renderWithApp(
        <Provider store={store}>
          <ExampleDetail />
        </Provider>
      )
    )

    await screen.findByText('Example Process')
    await user.click(screen.getByRole('tab', { name: 'detail.tab.execute' }))

    const executeButtonLabels = await screen.findAllByText('exec.execute')
    const executeButton = executeButtonLabels
      .map((node) => node.closest('button'))
      .find((button): button is HTMLButtonElement => button instanceof HTMLButtonElement)

    expect(executeButton).toBeDefined()
    await user.click(executeButton!)

    await waitFor(() => {
      expect(executePreviewMock).toHaveBeenCalledWith({
        code: 'example-1',
        modelType: 'BPMN',
        xml: '<definitions/>',
        paramsJson: '{}',
      })
    })
    expect(await screen.findByText(/"output": "done"/)).toBeInTheDocument()
    expect(screen.getByText('Draft preview completed (mock)')).toBeInTheDocument()
  })

  it('coalesces rapid execute clicks into one server execution', async () => {
    let finish!: (value: { success: boolean; message: string; json: string }) => void
    executePreviewMock.mockReturnValueOnce(
      new Promise((resolve) => {
        finish = resolve
      })
    )

    render(
      renderWithApp(
        <Provider store={store}>
          <ExampleDetail />
        </Provider>
      )
    )

    await screen.findByText('Example Process')
    const executeButton = screen.getAllByText('exec.execute')[0]?.closest('button')
    expect(executeButton).toBeDefined()

    fireEvent.click(executeButton!)
    fireEvent.click(executeButton!)

    try {
      expect(executePreviewMock).toHaveBeenCalledTimes(1)
      expect(await screen.findAllByText('exec.executing')).toHaveLength(2)
    } finally {
      await act(async () => finish({ success: true, message: 'Completed', json: '{}' }))
    }
  })

  it('keeps a pending preview reserved when the next example has loaded', async () => {
    let finish!: (value: { success: boolean; message: string; json: string }) => void
    executePreviewMock.mockReturnValueOnce(
      new Promise((resolve) => {
        finish = resolve
      })
    )
    const page = renderDetail()
    await screen.findByText('Example Process')
    fireEvent.click(screen.getByRole('button', { name: /exec\.execute$/ }))
    expect(executePreviewMock).toHaveBeenCalledOnce()

    useParamsMock.mockReturnValue({ id: 'example-2' })
    page.rerender(
      renderWithApp(
        <Provider store={store}>
          <ExampleDetail />
        </Provider>
      )
    )
    try {
      await waitFor(() => expect(getExample).toHaveBeenCalledWith('example-2'))
      await screen.findByText('Example Process')
      const run = screen.getAllByRole('button', { name: /exec\.(execute|executing)$/ })[0]
      fireEvent.click(run)
      expect(executePreviewMock).toHaveBeenCalledOnce()
      expect(run).toBeDisabled()
    } finally {
      await act(async () => finish({ success: true, message: 'Old preview complete', json: '{}' }))
    }

    const nextRun = await screen.findByRole('button', { name: /exec\.execute$/ })
    expect(nextRun).toBeEnabled()
    expect(screen.queryByText('Old preview complete')).not.toBeInTheDocument()
  })

  it.each([true, false])(
    'does not notify from the previous preview while the next example is loading (success=%s)',
    async (success) => {
      let finish!: (value: { success: boolean; message: string; json: string }) => void
      executePreviewMock.mockReturnValueOnce(
        new Promise((resolve) => {
          finish = resolve
        })
      )
      const page = renderDetail()
      await screen.findByText('Example Process')
      fireEvent.click(screen.getByRole('button', { name: /exec\.execute$/ }))
      await waitFor(() => expect(executePreviewMock).toHaveBeenCalledOnce())

      useParamsMock.mockReturnValue({ id: 'example-2' })
      vi.mocked(getExample).mockReturnValueOnce(new Promise(() => undefined))
      page.rerender(
        renderWithApp(
          <Provider store={store}>
            <ExampleDetail />
          </Provider>
        )
      )
      await screen.findByText('Loading...')
      await act(async () => finish({ success, message: 'Old preview complete', json: '{}' }))

      expect(screen.queryByText('exec.success')).not.toBeInTheDocument()
      expect(screen.queryByText('exec.failed: Old preview complete')).not.toBeInTheDocument()
    }
  )

  it('shows a warning before running the draft on the server', async () => {
    const user = userEvent.setup()

    render(
      renderWithApp(
        <Provider store={store}>
          <ExampleDetail />
        </Provider>
      )
    )

    await screen.findByText('Example Process')
    await user.click(screen.getByRole('tab', { name: 'detail.tab.execute' }))

    const alert = await screen.findByRole('alert')
    expect(alert).toHaveClass('ant-alert-warning')
    expect(alert).toHaveTextContent('exec.title')
    expect(alert).toHaveTextContent('exec.desc')
  })

  it('opens the shared Durable preview without invoking the PROCESS preview endpoint', async () => {
    getExecutionCapabilitiesMock.mockResolvedValue(durableCapabilities)
    startDurablePreviewMock.mockRejectedValue(new Error('response lost'))
    renderDetail()

    await screen.findByText('Example Process')
    fireEvent.click(screen.getByRole('button', { name: /exec\.execute$/ }))
    const start = await screen.findByRole('button', { name: 'durable.startPreview' })
    expect(executePreviewMock).not.toHaveBeenCalled()
    expect(startDurablePreviewMock).not.toHaveBeenCalled()

    const paramsJson = '{"negativeZero":-0.0,"amount":1.00,"largeInteger":9007199254740993}'
    fireEvent.change(screen.getByRole('textbox', { name: 'durable.params' }), {
      target: { value: paramsJson },
    })
    fireEvent.click(start)
    fireEvent.click(start)
    expect(startDurablePreviewMock).toHaveBeenCalledOnce()
    const runId = startDurablePreviewMock.mock.calls[0]![0].runId as string
    expect(startDurablePreviewMock).toHaveBeenCalledWith({
      runId,
      code: 'example-1',
      modelType: 'BPMN',
      xml: '<definitions/>',
      paramsJson,
    })
    await screen.findByText('response lost')
    expect(screen.getByRole('link', { name: runId })).toHaveAttribute(
      'href',
      `/operate/durable-runs?runId=${runId}`
    )
    expect(start).toBeDisabled()
    fireEvent.click(screen.getByRole('tab', { name: 'detail.tab.overview' }))
    fireEvent.click(screen.getByRole('button', { name: /exec\.execute$/ }))
    expect(screen.getByRole('link', { name: runId })).toBeInTheDocument()
    expect(startDurablePreviewMock).toHaveBeenCalledOnce()
    expect(executePreviewMock).not.toHaveBeenCalled()
  })

  it('does not execute while host capabilities are unknown', async () => {
    getExecutionCapabilitiesMock.mockReturnValue(new Promise(() => undefined))
    renderDetail()

    await screen.findByText('Example Process')
    const quickExecute = screen.getByRole('button', { name: /exec\.execute$/ })
    expect(quickExecute).toBeDisabled()
    fireEvent.click(quickExecute)
    fireEvent.click(screen.getByRole('tab', { name: 'detail.tab.execute' }))
    expect(await screen.findByText('durable.loadingCapabilities')).toBeInTheDocument()
    expect(executePreviewMock).not.toHaveBeenCalled()
    expect(startDurablePreviewMock).not.toHaveBeenCalled()
  })

  it('fails closed after a capability error and enables preview after an explicit retry', async () => {
    getExecutionCapabilitiesMock.mockRejectedValueOnce(new Error('capabilities unavailable'))
    renderDetail()

    await screen.findByText('Example Process')
    fireEvent.click(screen.getByRole('tab', { name: 'detail.tab.execute' }))
    await screen.findByText('capabilities unavailable')
    expect(screen.getByRole('button', { name: /exec\.execute$/ })).toBeDisabled()
    expect(executePreviewMock).not.toHaveBeenCalled()
    expect(startDurablePreviewMock).not.toHaveBeenCalled()
    fireEvent.click(screen.getByRole('button', { name: 'common.retry' }))
    await screen.findByRole('textbox', { name: 'exec.params' })
    fireEvent.click(screen.getAllByRole('button', { name: /exec\.execute$/ })[0]!)
    await waitFor(() => expect(executePreviewMock).toHaveBeenCalledOnce())
    expect(getExecutionCapabilitiesMock).toHaveBeenCalledTimes(2)
    expect(startDurablePreviewMock).not.toHaveBeenCalled()
  })

  it.each([
    ['PROCESS preview disabled', { ...processCapabilities, previewEnabled: false }],
    [
      'DURABLE production',
      { ...durableCapabilities, environment: 'PRODUCTION', previewEnabled: false },
    ],
    ['DURABLE admission disabled', { ...durableCapabilities, admissionEnabled: false }],
  ] as const)('does not submit when %s', async (_name, capabilities) => {
    getExecutionCapabilitiesMock.mockResolvedValue(capabilities)
    renderDetail()

    await screen.findByText('Example Process')
    const quickExecute = screen.getByRole('button', { name: /exec\.execute$/ })
    expect(quickExecute).toBeDisabled()
    fireEvent.click(quickExecute)
    fireEvent.click(screen.getByRole('tab', { name: 'detail.tab.execute' }))
    const submit =
      capabilities.target === 'DURABLE'
        ? await screen.findByRole('button', { name: 'durable.startPreview' })
        : screen.getAllByRole('button', { name: /exec\.execute$/ })[0]!
    expect(submit).toBeDisabled()
    fireEvent.click(submit)
    expect(executePreviewMock).not.toHaveBeenCalled()
    expect(startDurablePreviewMock).not.toHaveBeenCalled()
  })

  it('uses the model-specific filename in the code tab', async () => {
    const user = userEvent.setup()

    vi.mocked(getExample).mockResolvedValueOnce({
      id: 'example-1',
      name: 'Example Process',
      description: 'Example description',
      category: 'basics',
      duration: '5m',
      difficulty: 3,
      level: 0,
      tags: ['demo'],
      modelType: 'TBBPM',
      code: '<bpm/>',
      overview: 'Overview',
      documentation: 'Docs',
      explanation: '',
      keyConcepts: [],
      nextSteps: '',
      whatYouWillLearn: [],
    })

    render(
      renderWithApp(
        <Provider store={store}>
          <ExampleDetail />
        </Provider>
      )
    )

    await screen.findByText('Example Process')
    await user.click(screen.getByRole('tab', { name: 'detail.tab.code' }))

    expect(screen.getByText('<bpm/>')).toHaveAttribute('data-filename', 'example-1.bpm')
  })

  it('does not translate an already localized English example with fallback content', async () => {
    useFallbackTranslation = true
    renderDetail()

    expect(await screen.findByRole('heading', { name: 'Example Process' })).toBeInTheDocument()
    expect(screen.queryByRole('heading', { name: '中文示例' })).not.toBeInTheDocument()
  })

  it('translates the current load error again when the language changes without refetching', async () => {
    useParamsMock.mockReturnValue({ id: 'missing-example' })
    vi.mocked(getExample).mockRejectedValueOnce(new Error('Example not found: missing-example'))
    const page = renderDetail()
    await screen.findByText('error.exampleNotFound')

    translationLanguage = 'zh'
    page.rerender(
      renderWithApp(
        <Provider store={store}>
          <ExampleDetail />
        </Provider>
      )
    )

    expect(await screen.findByText('找不到此示例')).toBeInTheDocument()
    expect(getExample).toHaveBeenCalledTimes(1)
  })

  it('retries a transient detail load failure in place', async () => {
    let complete!: (example: Example) => void
    vi.mocked(getExample)
      .mockRejectedValueOnce(new Error('Network unavailable'))
      .mockImplementationOnce(
        () =>
          new Promise<Example>((resolve) => {
            complete = resolve
          })
      )
    renderDetail()
    await screen.findByText('error.networkError')
    fireEvent.click(screen.getByRole('button', { name: 'common.retry' }))
    expect(screen.queryByText('error.networkError')).not.toBeInTheDocument()
    await screen.findByText('Loading...')
    await waitFor(() => expect(getExample).toHaveBeenCalledTimes(2))
    await act(async () => complete(fixtureExample('example-1')))
    expect(await screen.findByRole('heading', { name: 'Example example-1' })).toBeVisible()
    expect(navigateMock).not.toHaveBeenCalled()
  })

  it('ignores a late failed retry after opening another example', async () => {
    let fail!: (error: Error) => void
    vi.mocked(getExample)
      .mockRejectedValueOnce(new Error('Network unavailable'))
      .mockImplementationOnce(
        () =>
          new Promise<Example>((_resolve, reject) => {
            fail = reject
          })
      )
      .mockResolvedValueOnce(fixtureExample('example-2'))
    const page = renderDetail()
    await screen.findByText('error.networkError')
    fireEvent.click(screen.getByRole('button', { name: 'common.retry' }))
    await waitFor(() => expect(getExample).toHaveBeenCalledTimes(2))
    useParamsMock.mockReturnValue({ id: 'example-2' })
    page.rerender(
      renderWithApp(
        <Provider store={store}>
          <ExampleDetail />
        </Provider>
      )
    )
    expect(await screen.findByRole('heading', { name: 'Example example-2' })).toBeVisible()
    await act(async () => fail(new Error('Obsolete network failure')))
    expect(screen.queryByText('error.networkError')).not.toBeInTheDocument()
    expect(screen.getByRole('heading', { name: 'Example example-2' })).toBeVisible()
  })

  it.each(['', '   \n\t'])(
    'does not expose source-dependent actions for blank XML: %j',
    async (code) => {
      vi.mocked(getExample).mockResolvedValueOnce(fixtureExample('example-1', code))
      renderDetail()
      await screen.findByRole('heading', { name: 'Example example-1' })
      expect(screen.getByRole('button', { name: 'detail.openInDesigner' })).toBeDisabled()
      expect(screen.getByRole('button', { name: /exec\.execute$/ })).toBeDisabled()
      expect(screen.getByRole('button', { name: 'common.download' })).toBeDisabled()
      expect(screen.getByText('detail.noCode')).toBeVisible()
      fireEvent.click(screen.getByRole('tab', { name: 'detail.tab.execute' }))
      expect(screen.queryByRole('textbox', { name: 'exec.params' })).not.toBeInTheDocument()
      expect(screen.queryByRole('button', { name: 'durable.startPreview' })).not.toBeInTheDocument()
      expect(executePreviewMock).not.toHaveBeenCalled()
      expect(startDurablePreviewMock).not.toHaveBeenCalled()
      expect(navigateMock).not.toHaveBeenCalled()
    }
  )

  it('localizes a missing example instead of exposing the internal error message', async () => {
    useParamsMock.mockReturnValue({ id: 'missing-example' })
    vi.mocked(getExample).mockRejectedValueOnce(new Error('Example not found: missing-example'))

    render(
      renderWithApp(
        <Provider store={store}>
          <ExampleDetail />
        </Provider>
      )
    )

    expect(await screen.findByText('error.exampleNotFound')).toBeInTheDocument()
    expect(screen.queryByText('Example not found: missing-example')).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'common.retry' })).not.toBeInTheDocument()
  })
})
