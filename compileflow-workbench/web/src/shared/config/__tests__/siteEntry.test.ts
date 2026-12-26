import { afterEach, describe, expect, it, vi } from 'vitest'

import { LANGUAGE_STORAGE_KEY } from '@/shared/i18n'

const originalUrl = window.location.href
const originalState = window.history.state

async function start(path: string, standalone = true) {
  window.history.replaceState({ idx: 3 }, '', path)
  vi.resetModules()
  const config = await import('../buildConfig')
  vi.spyOn(config, 'isStandaloneMode').mockReturnValue(standalone)
  const { default: i18n, i18nReady } = await import('@/shared/i18n')
  await i18nReady
  return i18n.resolvedLanguage
}

describe('Website language handoff', () => {
  afterEach(() => {
    vi.restoreAllMocks()
    delete document.documentElement.dataset.compileflowSite
    window.history.replaceState(originalState, '', originalUrl)
    localStorage.removeItem(LANGUAGE_STORAGE_KEY)
  })

  it('consumes only the site language, keeping the route and state across refresh', async () => {
    document.documentElement.dataset.compileflowSite = 'true'
    localStorage.removeItem(LANGUAGE_STORAGE_KEY)
    const hash = '#/build/designer?modelType=tbbpm&exampleId=learn.tbbpm.parallel&source=example'
    expect(await start('/workbench/?lang=zh&from=docs' + hash)).toBe('zh')
    expect(window.location.search).toBe('?from=docs')
    expect(window.location.hash).toBe(hash)
    expect(window.history.state).toEqual({ idx: 3 })
    expect(localStorage.getItem(LANGUAGE_STORAGE_KEY)).toBe('zh')
    expect(await start(window.location.href)).toBe('zh')
  })

  it('honors a saved choice over the site hint and leaves the hash query untouched', async () => {
    document.documentElement.dataset.compileflowSite = 'true'
    localStorage.setItem(LANGUAGE_STORAGE_KEY, 'en')
    expect(await start('/workbench/?lang=zh#/learn/examples?lang=zh')).toBe('en')
    expect(window.location.search).toBe('')
    expect(window.location.hash).toBe('#/learn/examples?lang=zh')
    expect(localStorage.getItem(LANGUAGE_STORAGE_KEY)).toBe('en')
  })

  it.each([
    [true, 'false'],
    [false, 'true'],
  ] as const)('ignores the site hint in standalone=%s with site=%s', async (standalone, marker) => {
    document.documentElement.dataset.compileflowSite = marker
    localStorage.setItem(LANGUAGE_STORAGE_KEY, 'zh')
    expect(await start('/workbench/?lang=en#/operate', standalone)).toBe('zh')
    expect(window.location.search).toBe('?lang=en')
    expect(window.location.hash).toBe('#/operate')
  })
})
