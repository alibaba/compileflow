import { fireEvent, render, screen } from '@testing-library/react'
import { Suspense } from 'react'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'

import i18n, { i18nReady } from '@/shared/i18n'

import ErrorBoundary from '../ErrorBoundary'
import { lazyRoute } from '../lazyRoute'

beforeEach(async () => {
  await i18nReady
  vi.spyOn(console, 'error').mockImplementation(() => {})
})
afterEach(() => {
  vi.restoreAllMocks()
})

function retry() {
  return screen.findByRole('button', { name: new RegExp(i18n.t('errorBoundary.retry')) })
}

it('runs one new import per explicit retry and retains a successful module', async () => {
  const load = vi
    .fn(async () => ({ default: () => <main>Recovered</main> }))
    .mockRejectedValueOnce(new TypeError('offline'))
    .mockRejectedValueOnce(new TypeError('still offline'))
  const Page = lazyRoute(load)
  const view = () => (
    <ErrorBoundary>
      <Suspense fallback="loading">
        <Page />
      </Suspense>
    </ErrorBoundary>
  )
  const { rerender } = render(view())
  const button = await retry()
  expect(screen.getByText(i18n.t('errorBoundary.routeLoadDescription'))).toBeInTheDocument()
  expect(
    screen.getByRole('button', { name: i18n.t('errorBoundary.reloadPage') })
  ).toBeInTheDocument()
  expect(load).toHaveBeenCalledTimes(1)
  fireEvent.click(button)
  const again = await retry()
  expect(load).toHaveBeenCalledTimes(2)
  fireEvent.click(again)
  expect(await screen.findByText('Recovered')).toBeInTheDocument()
  rerender(view())
  expect(screen.getByText('Recovered')).toBeInTheDocument()
  expect(load).toHaveBeenCalledTimes(3)
})

it('retries a rendering exception without evicting an already loaded route', async () => {
  let broken = true
  function Content() {
    if (broken) throw new TypeError('Failed to fetch dynamically imported module')
    return <main>Rendered again</main>
  }
  const load = vi.fn(async () => ({ default: Content }))
  const Page = lazyRoute(load)
  render(
    <ErrorBoundary>
      <Suspense fallback="loading">
        <Page />
      </Suspense>
    </ErrorBoundary>
  )
  const button = await retry()
  expect(screen.getByText(i18n.t('errorBoundary.description'))).toBeInTheDocument()
  expect(screen.queryByRole('button', { name: i18n.t('errorBoundary.reloadPage') })).toBeNull()
  broken = false
  fireEvent.click(button)
  expect(await screen.findByText('Rendered again')).toBeInTheDocument()
  expect(load).toHaveBeenCalledTimes(1)
})
