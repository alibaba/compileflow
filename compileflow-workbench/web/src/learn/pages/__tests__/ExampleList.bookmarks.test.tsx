import { fireEvent, render, screen, waitFor } from '@testing-library/react'
import { App } from 'antd'
import { MemoryRouter, Route, Routes, useLocation, useNavigate } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import type { Example } from '@/shared/contracts'

import ExampleList from '../ExampleList'

const mocks = vi.hoisted(() => ({
  load: vi.fn(),
  refresh: vi.fn(),
  bookmarkedIds: new Set<string>() as ReadonlySet<string> | null,
  t: (key: string, options?: { count?: number }) =>
    key === 'filters.resultCount' ? `results: ${options?.count}` : key,
}))

vi.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: mocks.t,
    i18n: { language: 'en', resolvedLanguage: 'en' },
  }),
}))
vi.mock('@/shared/api/examples', () => ({ getAllExamples: mocks.load }))
vi.mock('@/shared/examples/localizeExample', () => ({
  localizeExample: (example: Example) => example,
}))
vi.mock('@/learn/hooks/useExampleBookmarks', () => ({
  useExampleBookmarks: () => ({
    bookmarkedIds: mocks.bookmarkedIds,
    refresh: mocks.refresh,
  }),
}))

function example(id: string, name: string): Example {
  return {
    id,
    name,
    description: `${name} description`,
    category: 'basics',
    duration: '5 minutes',
    difficulty: 1,
    level: 0,
    tags: [],
    modelType: 'TBBPM',
    code: '<bpm/>',
    overview: '',
    documentation: '',
    explanation: '',
    nextSteps: '',
    keyConcepts: [],
    whatYouWillLearn: [],
  }
}

const catalog = [example('one', 'One'), example('two', 'Two')]

function RouteState() {
  const location = useLocation()
  return <output data-testid="location">{location.pathname + location.search}</output>
}

function Detail() {
  const location = useLocation()
  const navigate = useNavigate()
  const state = location.state as { examplesPath?: string } | null
  return (
    <button onClick={() => navigate(state?.examplesPath ?? '/learn/examples')}>
      Return to examples
    </button>
  )
}

function Page({ entry }: { entry: string }) {
  return (
    <App>
      <MemoryRouter initialEntries={[entry]}>
        <RouteState />
        <Routes>
          <Route path="/learn/examples" element={<ExampleList />} />
          <Route path="/learn/examples/:id" element={<Detail />} />
        </Routes>
      </MemoryRouter>
    </App>
  )
}

beforeEach(() => {
  vi.clearAllMocks()
  mocks.load.mockResolvedValue(catalog)
  mocks.bookmarkedIds = new Set(['one'])
})

describe('ExampleList bookmarks', () => {
  it('filters by the URL and keeps that state when opening a card and returning', async () => {
    const entry = '/learn/examples?bookmarked=1&search=One&level=0'
    render(<Page entry={entry} />)
    const selected = await screen.findByRole('button', { name: 'examples.bookmarkedOnly' })
    expect(selected).toHaveAttribute('aria-pressed', 'true')
    expect(screen.queryByRole('link', { name: 'examples.viewDetail: Two' })).not.toBeInTheDocument()
    fireEvent.click(screen.getByRole('link', { name: 'examples.viewDetail: One' }))
    fireEvent.click(screen.getByRole('button', { name: 'Return to examples' }))

    expect(await screen.findByRole('button', { name: 'examples.bookmarkedOnly' })).toHaveAttribute(
      'aria-pressed',
      'true'
    )
    expect(screen.getByTestId('location')).toHaveTextContent(entry)
    expect(screen.getByRole('textbox', { name: 'examples.search' })).toHaveValue('One')
  })

  it('clears the bookmark filter while preserving unrelated URL state', async () => {
    render(<Page entry="/learn/examples?source=shared" />)
    const toggle = await screen.findByRole('button', { name: 'examples.bookmarkedOnly' })
    fireEvent.click(toggle)
    expect(toggle).toHaveAttribute('aria-pressed', 'true')
    expect(screen.getByTestId('location')).toHaveTextContent('bookmarked=1')
    expect(screen.getAllByText('examples.bookmarkedOnly')).toHaveLength(2)
    expect(screen.queryByRole('link', { name: 'examples.viewDetail: Two' })).not.toBeInTheDocument()

    fireEvent.click(screen.getByRole('button', { name: 'filters.clear' }))
    expect(screen.getByTestId('location')).toHaveTextContent('/learn/examples?source=shared')
    expect(toggle).toHaveAttribute('aria-pressed', 'false')
    expect(screen.getByRole('link', { name: 'examples.viewDetail: Two' })).toBeInTheDocument()
  })

  it.each(['false', '0', 'true', 'invalid', ''])(
    'normalizes invalid bookmarked=%s',
    async (value) => {
      render(<Page entry={`/learn/examples?bookmarked=${value}&source=shared`} />)
      expect(
        await screen.findByRole('button', { name: 'examples.bookmarkedOnly' })
      ).toHaveAttribute('aria-pressed', 'false')
      await waitFor(() =>
        expect(screen.getByTestId('location')).toHaveTextContent('/learn/examples?source=shared')
      )
      expect(screen.getByRole('link', { name: 'examples.viewDetail: Two' })).toBeInTheDocument()
    }
  )

  it('explains an empty collection and offers all examples', async () => {
    mocks.bookmarkedIds = new Set(['removed'])
    render(<Page entry="/learn/examples?bookmarked=1" />)
    expect(await screen.findByRole('heading', { name: 'examples.noBookmarks' })).toBeInTheDocument()
    expect(screen.getByText('examples.noBookmarksHint')).toBeInTheDocument()
    expect(screen.queryByRole('heading', { name: 'examples.notFound' })).not.toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: 'examples.browseAll' }))

    expect(screen.getByTestId('location')).toHaveTextContent('/learn/examples')
    expect(screen.getByRole('link', { name: 'examples.viewDetail: One' })).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'examples.viewDetail: Two' })).toBeInTheDocument()
  })

  it('uses the ordinary no-match state when other filters hide existing bookmarks', async () => {
    render(<Page entry="/learn/examples?bookmarked=1&search=missing" />)
    expect(await screen.findByRole('heading', { name: 'examples.notFound' })).toBeInTheDocument()
    expect(screen.queryByRole('heading', { name: 'examples.noBookmarks' })).not.toBeInTheDocument()
  })

  it('keeps unreadable bookmark results unknown until retry succeeds', async () => {
    mocks.bookmarkedIds = null
    const page = render(<Page entry="/learn/examples?bookmarked=1" />)
    expect(await screen.findByText('examples.bookmarksUnavailable')).toBeInTheDocument()
    expect(screen.getByText('examples.resultsUnavailable')).toBeInTheDocument()
    expect(screen.getByText('—')).toBeInTheDocument()
    expect(screen.queryByRole('heading', { name: 'examples.noBookmarks' })).not.toBeInTheDocument()
    expect(screen.queryByRole('heading', { name: 'examples.notFound' })).not.toBeInTheDocument()
    expect(screen.queryByText('results: 0')).not.toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: 'common.retry' }))
    expect(mocks.refresh).toHaveBeenCalledOnce()

    mocks.bookmarkedIds = new Set(['two'])
    page.rerender(<Page entry="/learn/examples?bookmarked=1" />)
    expect(screen.getByRole('link', { name: 'examples.viewDetail: Two' })).toBeInTheDocument()
    expect(screen.queryByRole('link', { name: 'examples.viewDetail: One' })).not.toBeInTheDocument()
  })

  it('keeps normal browsing available when bookmark storage cannot be read', async () => {
    mocks.bookmarkedIds = null
    render(<Page entry="/learn/examples" />)
    expect(
      await screen.findByRole('link', { name: 'examples.viewDetail: One' })
    ).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'examples.viewDetail: Two' })).toBeInTheDocument()
    expect(screen.queryByText('examples.bookmarksUnavailable')).not.toBeInTheDocument()
  })

  it('gives catalog errors priority over bookmark storage errors', async () => {
    mocks.bookmarkedIds = null
    mocks.load.mockRejectedValueOnce(new Error('catalog unavailable'))
    render(<Page entry="/learn/examples?bookmarked=1" />)
    expect(await screen.findByText('error.networkError')).toBeInTheDocument()
    expect(screen.queryByText('examples.bookmarksUnavailable')).not.toBeInTheDocument()
    expect(screen.queryByRole('heading', { name: 'examples.noBookmarks' })).not.toBeInTheDocument()

    fireEvent.click(screen.getByRole('button', { name: 'common.retry' }))
    expect(await screen.findByText('examples.bookmarksUnavailable')).toBeInTheDocument()
    expect(mocks.load).toHaveBeenCalledTimes(2)
  })
})
