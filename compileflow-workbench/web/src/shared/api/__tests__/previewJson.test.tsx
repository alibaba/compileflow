import { fireEvent, render, screen, waitFor } from '@testing-library/react'
import { AxiosError, type AxiosRequestConfig, type InternalAxiosRequestConfig } from 'axios'
import type { ReactNode } from 'react'
import { Provider } from 'react-redux'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { store } from '@/app/store'
import { EngineDebugSection } from '@/authoring/designer/components/EngineDebugSection'
import ExampleDetail from '@/learn/pages/ExampleDetail'
import { renderWithApp } from '@/test/renderWithApp'

const { adapter } = vi.hoisted(() => ({ adapter: vi.fn() }))

// Keep the real Axios request/response transforms; replace only the network adapter.
vi.mock('axios', async (importOriginal) => {
  const actual = await importOriginal<typeof import('axios')>()
  return {
    ...actual,
    default: {
      ...actual.default,
      create: (config: AxiosRequestConfig) => actual.default.create({ ...config, adapter }),
    },
  }
})

vi.mock('react-i18next', () => ({
  useTranslation: () => ({
    i18n: { language: 'en', resolvedLanguage: 'en' },
    t: (key: string, options?: Record<string, unknown>) =>
      options?.error ? `${key}:${String(options.error)}` : key,
  }),
}))
vi.mock('react-router-dom', () => ({
  useParams: () => ({ id: 'example-1' }),
  useLocation: () => ({ state: null }),
  useNavigate: () => vi.fn(),
  Link: ({ children, to }: { children: ReactNode; to: string }) => <a href={to}>{children}</a>,
}))
vi.mock('@/shared/api/examples', () => ({
  getExample: async () => ({
    id: 'example-1',
    name: 'Numeric example',
    description: 'Example',
    category: 'basics',
    difficulty: 1,
    level: 'beginner',
    tags: [],
    modelType: 'BPMN',
    code: '<definitions/>',
  }),
  getAllExamples: async () => [],
}))
vi.mock('@/shared/components/CodeBlock', () => ({
  default: ({ code }: { code: string }) => <pre>{code}</pre>,
}))
vi.mock('@/shared/components/ExampleNavigation', () => ({ default: () => null }))
vi.mock('@/shared/components/FeedbackActions', () => ({ default: () => null }))
vi.mock('@/shared/components/TableOfContents', () => ({ default: () => null }))
vi.mock('@/learn/components/RelatedExamples', () => ({ default: () => null }))
vi.mock('@/learn/hooks/useLearningProgress', () => ({
  useLearningProgress: () => ({ setTotalExamples: vi.fn() }),
}))
vi.mock('@/learn/components/LearningProgressCard', () => ({ LearningProgressCard: () => null }))

const capabilities = {
  target: 'PROCESS',
  environment: 'PREVIEW',
  previewEnabled: true,
  admissionEnabled: true,
  resultsEnabled: false,
  operatorEnabled: false,
  routeCompletion: 'LOCAL_EXECUTABLE',
}
const numericJson =
  '{"long":9007199254740993,"decimal":1.00,"overflow":1E400,"tiny":-1e-400,"negativeZero":-0.0}'
const responseJson =
  '{"success":true,"message":"raw-preview-result","traceId":"trace-1","invocationId":"inv-1",' +
  '"processCode":"example-1","durationMs":1,"routing":{"namespace":"default"},"result":' +
  numericJson +
  '}'
const requestMetadata = { code: 'example-1', modelType: 'BPMN', xml: '<definitions/>' }

function reply(config: InternalAxiosRequestConfig, data: string) {
  return { data, status: 200, statusText: 'OK', headers: {}, config }
}

async function openPreview(view: 'designer' | 'example', paramsJson: string) {
  if (view === 'designer') {
    render(
      renderWithApp(
        <EngineDebugSection
          processCode="example-1"
          modelType="BPMN"
          flowXml="<definitions/>"
          paramsJson={paramsJson}
          onParamsJsonChange={vi.fn()}
        />
      )
    )
    return screen.findByRole('button', { name: /designer\.debug\.engineRun$/ })
  }
  render(
    renderWithApp(
      <Provider store={store}>
        <ExampleDetail />
      </Provider>
    )
  )
  await screen.findByText('Numeric example')
  fireEvent.click(screen.getByRole('tab', { name: 'detail.tab.execute' }))
  fireEvent.change(await screen.findByRole('textbox', { name: 'exec.params' }), {
    target: { value: paramsJson },
  })
  const buttons = screen.getAllByRole('button', { name: /exec\.execute$/ })
  return buttons[buttons.length - 1]!
}

function submissions(): InternalAxiosRequestConfig[] {
  return adapter.mock.calls
    .map(([config]) => config as InternalAxiosRequestConfig)
    .filter((config) => config.url === '/api/executions/preview')
}

describe('PROCESS preview JSON through the UI and real Axios transforms', () => {
  beforeEach(() => {
    adapter.mockReset().mockImplementation(async (config: InternalAxiosRequestConfig) => {
      if (config.url === '/api/execution-capabilities')
        return reply(config, JSON.stringify(capabilities))
      if (config.url === '/api/executions/preview') return reply(config, responseJson)
      throw new Error(`Unexpected request: ${config.url}`)
    })
  })

  it.each(['designer', 'example'] as const)(
    '%s sends numeric tokens unchanged from the input editor',
    async (view) => {
      fireEvent.click(await openPreview(view, numericJson))
      await waitFor(() => expect(submissions()).toHaveLength(1))
      expect(submissions()[0]?.data).toBe(
        JSON.stringify(requestMetadata).slice(0, -1) + ',"params":' + numericJson + '}'
      )
      expect(submissions()[0]?.headers.getContentType()).toBe('application/json')
    }
  )

  it.each(['designer', 'example'] as const)(
    '%s displays the original response JSON without numeric conversion',
    async (view) => {
      fireEvent.click(await openPreview(view, '{}'))
      const result = await screen.findByText(/"long"/, { selector: 'pre' })
      expect(result.textContent).toBe(responseJson)
      expect(submissions()).toHaveLength(1)
    }
  )

  it.each(['designer', 'example'] as const)(
    '%s leaves duplicate properties for the server to reject and does not retry',
    async (view) => {
      const duplicate = '{"amount":1.00,"amount":2.00}'
      adapter.mockImplementation(async (config: InternalAxiosRequestConfig) => {
        if (config.url === '/api/execution-capabilities')
          return reply(config, JSON.stringify(capabilities))
        throw new AxiosError('Bad Request', 'ERR_BAD_REQUEST', config, undefined, {
          ...reply(
            config,
            '{"type":"urn:compileflow:problem:invalid-argument",' +
              '"title":"Invalid request","status":400,"detail":"Duplicate JSON field amount",' +
              '"instance":"/api/executions/preview","code":"INVALID_ARGUMENT"}'
          ),
          status: 400,
          statusText: 'Bad Request',
        })
      })
      fireEvent.click(await openPreview(view, duplicate))
      await screen.findByText(/Duplicate JSON field amount/)
      expect(submissions()).toHaveLength(1)
      expect(submissions()[0]?.data).toContain('"params":' + duplicate)
    }
  )

  it.each(['designer', 'example'] as const)(
    '%s rejects a non-object locally without submitting',
    async (view) => {
      fireEvent.click(await openPreview(view, '[1,2]'))
      await screen.findByText(
        view === 'designer' ? 'designer.debug.engineInvalidParams' : 'exec.paramError'
      )
      expect(submissions()).toHaveLength(0)
    }
  )
})
