import { act, fireEvent, screen, waitFor } from '@testing-library/react'
import { MemoryRouter, useLocation } from 'react-router-dom'
import { describe, expect, it, vi } from 'vitest'

import { listBuiltInExamples } from '@/shared/api/builtInExamples'
import { getExecutionCapabilities } from '@/shared/api/execution'
import type { Example } from '@/shared/contracts'
import { renderWithAntd as render } from '@/test/renderWithAntd'

import { DeferredGlobalSearch, GlobalSearchTrigger } from '../DeferredGlobalSearch'
import { GlobalSearch } from '../GlobalSearch'

vi.mock('@/shared/api/execution', () => ({ getExecutionCapabilities: vi.fn() }))

function deferred<T>() {
  let resolve!: (value: T) => void
  const promise = new Promise<T>((resolvePromise) => {
    resolve = resolvePromise
  })
  return { promise, resolve }
}

function renderSearch(loadExamples: () => Promise<Example[]>, loadProcesses: () => Promise<[]>) {
  return render(
    <MemoryRouter>
      <GlobalSearch loadExamples={loadExamples} loadProcesses={loadProcesses} />
    </MemoryRouter>
  )
}

function SearchLocation() {
  const location = useLocation()
  return (
    <>
      <output data-testid="search-location">{location.pathname}</output>
      <output data-testid="search-return-path">{location.state?.examplesPath ?? ''}</output>
    </>
  )
}

describe('GlobalSearch example navigation', () => {
  it.each(['click', 'Enter'] as const)(
    'preserves the trimmed query for returning from a %s result',
    async (action) => {
      render(
        <MemoryRouter>
          <GlobalSearch
            loadExamples={async () =>
              listBuiltInExamples().filter((example) => example.id === 'learn.tbbpm.greeting')
            }
            loadProcesses={async () => []}
          />
          <SearchLocation />
        </MemoryRouter>
      )
      fireEvent.click(screen.getByRole('button', { name: /打开全局搜索/ }))
      const input = screen.getByRole('textbox', { name: '搜索示例和本地流程' })
      fireEvent.change(input, { target: { value: '  问候  ' } })
      const result = await screen.findByRole('button', { name: /TBBPM 问候流程/ })

      if (action === 'click') fireEvent.click(result)
      else fireEvent.keyDown(input, { key: 'Enter', code: 'Enter' })

      await waitFor(() =>
        expect(screen.getByTestId('search-location')).toHaveTextContent(
          '/learn/examples/learn.tbbpm.greeting'
        )
      )
      await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
      const returnPath = screen.getByTestId('search-return-path').textContent
      expect(returnPath).toBeTruthy()
      const returnUrl = new URL(returnPath!, window.location.origin)
      expect(returnUrl.pathname).toBe('/learn/examples')
      expect(returnUrl.searchParams.get('search')).toBe('问候')
    }
  )
})

describe('GlobalSearch catalog lifecycle', () => {
  it.each(['PROCESS', 'DURABLE'] as const)(
    'shows only valid execution quick links for %s',
    async (target) => {
      vi.mocked(getExecutionCapabilities).mockResolvedValue({
        target,
        environment: 'PRODUCTION',
        admissionEnabled: true,
        previewEnabled: false,
        resultsEnabled: target === 'DURABLE',
        operatorEnabled: target === 'DURABLE',
        routeCompletion: target === 'PROCESS' ? 'LOCAL_EXECUTABLE' : 'AUTHORITY_VISIBLE',
      })
      renderSearch(
        async () => [],
        async () => []
      )
      fireEvent.click(screen.getByRole('button', { name: /打开全局搜索/ }))
      expect(await screen.findByRole('button', { name: /执行与运行/ })).toBeInTheDocument()
      if (target === 'PROCESS') {
        expect(screen.getByRole('button', { name: /搜索执行日志/ })).toBeInTheDocument()
        expect(screen.getByRole('button', { name: /查看运行指标/ })).toBeInTheDocument()
      } else {
        expect(screen.queryByRole('button', { name: /搜索执行日志/ })).not.toBeInTheDocument()
        expect(screen.queryByRole('button', { name: /查看运行指标/ })).not.toBeInTheDocument()
      }
    }
  )

  it('defers search code and catalog reads until the first user intent', async () => {
    const loadExamples = vi.fn<() => Promise<Example[]>>().mockResolvedValue(listBuiltInExamples())
    const loadProcesses = vi.fn<() => Promise<[]>>().mockResolvedValue([])
    render(
      <MemoryRouter>
        <DeferredGlobalSearch loadExamples={loadExamples} loadProcesses={loadProcesses}>
          {(show) => <GlobalSearchTrigger onClick={show} />}
        </DeferredGlobalSearch>
      </MemoryRouter>
    )

    expect(loadExamples).not.toHaveBeenCalled()
    expect(loadProcesses).not.toHaveBeenCalled()

    fireEvent.click(screen.getByRole('button', { name: /打开全局搜索/ }))
    await act(async () => {
      await vi.dynamicImportSettled()
    })
    await waitFor(() => expect(loadExamples).toHaveBeenCalledTimes(1))
    expect(loadProcesses).toHaveBeenCalledTimes(1)
    expect(await screen.findByRole('dialog')).toBeInTheDocument()
  })

  it('does not claim there are no matches while the search catalog is loading', async () => {
    const examples = deferred<Example[]>()
    const processes = deferred<[]>()
    renderSearch(
      () => examples.promise,
      () => processes.promise
    )

    fireEvent.click(screen.getByRole('button', { name: /打开全局搜索/ }))
    fireEvent.change(screen.getByRole('textbox', { name: '搜索示例和本地流程' }), {
      target: { value: '问候' },
    })

    expect(screen.getByRole('status')).toHaveTextContent('正在读取示例和流程')
    expect(screen.queryByText('没有匹配结果。也可直接打开下方页面。')).not.toBeInTheDocument()

    await act(async () => {
      examples.resolve(listBuiltInExamples())
      processes.resolve([])
      await Promise.all([examples.promise, processes.promise])
    })

    expect(await screen.findByText('TBBPM 问候流程')).toBeInTheDocument()
  })

  it('reports failed sources and retries them without reopening the dialog', async () => {
    const loadExamples = vi
      .fn<() => Promise<Example[]>>()
      .mockRejectedValueOnce(new Error('offline'))
      .mockResolvedValueOnce(listBuiltInExamples())
    const loadProcesses = vi.fn<() => Promise<[]>>().mockResolvedValue([])
    renderSearch(loadExamples, loadProcesses)

    fireEvent.click(screen.getByRole('button', { name: /打开全局搜索/ }))
    expect(await screen.findByText('部分搜索结果未能加载，请重试。')).toBeInTheDocument()

    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }))
    await waitFor(() => expect(loadExamples).toHaveBeenCalledTimes(2))
    await waitFor(() =>
      expect(screen.queryByText('部分搜索结果未能加载，请重试。')).not.toBeInTheDocument()
    )
    expect(screen.getByRole('dialog')).toBeInTheDocument()
  })

  it('refreshes the catalog whenever the dialog is reopened', async () => {
    const loadExamples = vi.fn<() => Promise<Example[]>>().mockResolvedValue(listBuiltInExamples())
    const loadProcesses = vi.fn<() => Promise<[]>>().mockResolvedValue([])
    renderSearch(loadExamples, loadProcesses)

    fireEvent.click(screen.getByRole('button', { name: /打开全局搜索/ }))
    await waitFor(() => expect(loadExamples).toHaveBeenCalledTimes(1))
    fireEvent.keyDown(window, { key: 'Escape' })
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())

    fireEvent.click(screen.getByRole('button', { name: /打开全局搜索/ }))
    await waitFor(() => expect(loadExamples).toHaveBeenCalledTimes(2))
    expect(loadProcesses).toHaveBeenCalledTimes(2)
  })
})
