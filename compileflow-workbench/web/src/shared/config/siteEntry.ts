import { isStandaloneMode } from './buildConfig'

export function isSiteWorkbench(): boolean {
  return (
    typeof document !== 'undefined' &&
    document.documentElement.dataset.compileflowSite === 'true' &&
    isStandaloneMode()
  )
}

// The site passes its language before the hash. Leave the application's route,
// query, selected example and router history state intact.
export function consumeSiteLanguage(): 'en' | 'zh' | undefined {
  if (!isSiteWorkbench()) return
  const url = new URL(window.location.href)
  const language = url.searchParams.get('lang')
  if (language === null) return
  url.searchParams.delete('lang')
  window.history.replaceState(window.history.state, '', url)
  return language === 'en' || language === 'zh' ? language : undefined
}
