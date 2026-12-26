import i18n, { type BackendModule } from 'i18next'
import LanguageDetector from 'i18next-browser-languagedetector'
import { initReactI18next } from 'react-i18next'

import { consumeSiteLanguage, isSiteWorkbench } from '@/shared/config/siteEntry'

export type WorkbenchLanguage = 'en' | 'zh'
export const LANGUAGE_STORAGE_KEY = 'compileflow:language'

export function loadCatalog(language: WorkbenchLanguage) {
  return language === 'en' ? import('./en') : import('./zh')
}

export function rememberLanguage(language: WorkbenchLanguage, { preserveExisting = false } = {}) {
  try {
    if (preserveExisting) {
      const saved = localStorage.getItem(LANGUAGE_STORAGE_KEY)
      if (saved === 'en' || saved === 'zh') return
    }
    localStorage.setItem(LANGUAGE_STORAGE_KEY, language)
  } catch {
    // Storage is optional; the in-memory locale remains usable.
  }
}

// Ship only the selected language on startup. Catalog parity is verified in tests,
// so supported languages do not need to download a second complete catalog.
const localCatalogBackend: BackendModule = {
  type: 'backend',
  init: () => undefined,
  read(language, namespace, callback) {
    if (namespace !== 'translation' || !['en', 'zh'].includes(language)) {
      callback(new Error('Unsupported Workbench translation catalog'), false)
      return
    }
    const catalog = loadCatalog(language as WorkbenchLanguage)
    void catalog.then(
      ({ default: translations }) => callback(null, translations),
      (error: unknown) => callback(error instanceof Error ? error : new Error(String(error)), false)
    )
  },
}

const detector = new LanguageDetector()
detector.addDetector({ name: 'site', lookup: consumeSiteLanguage })

export const i18nReady = i18n
  .use(detector)
  .use(localCatalogBackend)
  .use(initReactI18next)
  .init({
    fallbackLng: (language) => {
      const base = language?.split('-')[0]
      return base === 'en' || base === 'zh' ? [] : ['zh']
    },
    supportedLngs: ['en', 'zh'],
    load: 'languageOnly',

    interpolation: {
      escapeValue: false,
    },

    detection: {
      order: ['localStorage', 'site', 'navigator'],
      caches: [], // Commit the preference only after a catalog is available.
      lookupLocalStorage: LANGUAGE_STORAGE_KEY,
    },
  })
  .then(async () => {
    if (!i18n.resolvedLanguage || !i18n.hasResourceBundle(i18n.resolvedLanguage, 'translation')) {
      // A stale deployment or failed chunk must not leave the app full of translation keys.
      const alternative = i18n.language?.startsWith('en') ? 'zh' : 'en'
      const { default: translations } = await loadCatalog(alternative)
      i18n.addResourceBundle(alternative, 'translation', translations)
      await i18n.changeLanguage(alternative)
    }
    const loaded = i18n.resolvedLanguage
    if (loaded !== 'en' && loaded !== 'zh')
      throw new Error('Workbench language catalog could not be loaded')
    // A fallback catalog or concurrent startup must not replace a saved choice.
    rememberLanguage(loaded, { preserveExisting: isSiteWorkbench() })
  })

export default i18n
