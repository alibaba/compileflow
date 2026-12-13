import {
  createContext,
  ReactNode,
  useCallback,
  useContext,
  useEffect,
  useRef,
  useState,
} from 'react'
import { useTranslation } from 'react-i18next'

import i18n, {
  LANGUAGE_STORAGE_KEY,
  loadCatalog,
  rememberLanguage,
  type WorkbenchLanguage,
} from '@/shared/i18n'

import styles from './LanguageContext.module.css'

export type Language = WorkbenchLanguage

function isLanguage(value: string | null): value is Language {
  return value === 'zh' || value === 'en'
}

interface LanguageContextType {
  language: Language
  setLanguage: (lang: Language) => void
  t: (key: string) => string
}

const LanguageContext = createContext<LanguageContextType | undefined>(undefined)

export const LanguageProvider = ({ children }: { children: ReactNode }) => {
  // react-i18next replaces its wrapper object on language changes. Keep the
  // transaction and storage listener bound to the stable application instance.
  const { t } = useTranslation()

  const currentLanguage: Language = i18n.resolvedLanguage === 'en' ? 'en' : 'zh'

  useEffect(() => {
    if (typeof document !== 'undefined') {
      document.documentElement.lang = currentLanguage === 'en' ? 'en' : 'zh-CN'
    }
  }, [currentLanguage])

  const intent = useRef(0)
  const [failedLanguage, setFailedLanguage] = useState<Language | null>(null)
  const switchLanguage = useCallback(async (lang: Language, persist = true) => {
    const request = ++intent.current
    setFailedLanguage(null)
    try {
      if (!i18n.hasResourceBundle(lang, 'translation')) {
        const { default: translations } = await loadCatalog(lang)
        if (request !== intent.current) return
        i18n.addResourceBundle(lang, 'translation', translations)
      }
      if (request !== intent.current) return
      await i18n.changeLanguage(lang)
      if (persist && request === intent.current && i18n.resolvedLanguage === lang)
        rememberLanguage(lang)
    } catch {
      if (request === intent.current) {
        // A failed cross-tab load must not overwrite another tab's committed preference.
        setFailedLanguage(lang)
      }
    }
  }, [])

  useEffect(() => {
    const syncLanguage = (event: StorageEvent) => {
      if (event.key === LANGUAGE_STORAGE_KEY && isLanguage(event.newValue)) {
        void switchLanguage(event.newValue, false)
      }
    }
    window.addEventListener('storage', syncLanguage)
    return () => {
      intent.current += 1
      window.removeEventListener('storage', syncLanguage)
    }
  }, [switchLanguage])

  const setLanguage = (lang: Language) => {
    void switchLanguage(lang)
  }

  return (
    <LanguageContext.Provider value={{ language: currentLanguage, setLanguage, t }}>
      {children}
      {failedLanguage && (
        <div role="alert" className={styles.failure}>
          <span>{t('common.languageLoadFailed')}</span>
          <button
            type="button"
            onClick={() => {
              void switchLanguage(failedLanguage)
            }}
          >
            {t('common.retry')}
          </button>
          <button type="button" onClick={() => setFailedLanguage(null)}>
            {t('common.close')}
          </button>
        </div>
      )}
    </LanguageContext.Provider>
  )
}

export const useLanguage = () => {
  const context = useContext(LanguageContext)
  if (!context) {
    throw new Error('useLanguage must be used within LanguageProvider')
  }
  return context
}
