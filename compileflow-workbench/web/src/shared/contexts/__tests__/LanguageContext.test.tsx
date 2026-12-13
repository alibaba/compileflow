import { act, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'

import i18n, * as catalogs from '@/shared/i18n'

import { LanguageProvider, useLanguage } from '../LanguageContext'

function LanguageProbe() {
  const { language, setLanguage } = useLanguage()
  return (
    <>
      <span data-testid="locale">{language}</span>
      <button onClick={() => setLanguage('en')}>English</button>
      <button onClick={() => setLanguage('zh')}>Chinese</button>
    </>
  )
}

describe('LanguageProvider', () => {
  afterEach(async () => {
    vi.restoreAllMocks()
    await act(async () => {
      await i18n.changeLanguage('zh')
    })
  })

  it('keeps the app usable when browser storage access is denied', async () => {
    vi.spyOn(localStorage, 'getItem').mockImplementation(() => {
      throw new DOMException('Storage is blocked', 'SecurityError')
    })
    await act(async () => {
      expect(() =>
        render(
          <LanguageProvider>
            <span>content</span>
          </LanguageProvider>
        )
      ).not.toThrow()
    })
  })

  it('keeps the document language synchronized with the selected locale', async () => {
    const { rerender } = render(
      <LanguageProvider>
        <span>content</span>
      </LanguageProvider>
    )

    await waitFor(() => expect(document.documentElement.lang).toBe('zh-CN'))

    await act(async () => {
      await i18n.changeLanguage('en')
    })
    rerender(
      <LanguageProvider>
        <span>content</span>
      </LanguageProvider>
    )

    await waitFor(() => expect(document.documentElement.lang).toBe('en'))
  })

  it('keeps the loaded locale and preference when a requested catalog fails', async () => {
    await i18n.changeLanguage('zh')
    localStorage.setItem('compileflow:language', 'zh')
    const en = i18n.getResourceBundle('en', 'translation')
    i18n.removeResourceBundle('en', 'translation')
    const load = vi.spyOn(catalogs, 'loadCatalog').mockRejectedValue(new Error('network failure'))
    try {
      render(
        <LanguageProvider>
          <LanguageProbe />
        </LanguageProvider>
      )
      fireEvent.click(screen.getByRole('button', { name: 'English' }))
      expect(await screen.findByRole('alert')).toHaveTextContent('无法加载所选语言')
      expect(screen.getByTestId('locale')).toHaveTextContent('zh')
      expect(localStorage.getItem('compileflow:language')).toBe('zh')
      load.mockResolvedValue({ default: en ?? (await import('@/shared/i18n/en')).default })
      fireEvent.click(screen.getByRole('button', { name: '重试' }))
      await waitFor(() => {
        expect(screen.getByTestId('locale')).toHaveTextContent('en')
        expect(localStorage.getItem('compileflow:language')).toBe('en')
      })
      expect(screen.queryByRole('alert')).not.toBeInTheDocument()
    } finally {
      if (en) i18n.addResourceBundle('en', 'translation', en)
    }
  })

  it('synchronizes language changes from another tab', async () => {
    render(
      <LanguageProvider>
        <span>content</span>
      </LanguageProvider>
    )

    act(() => {
      window.dispatchEvent(
        Object.assign(new Event('storage'), { key: 'compileflow:language', newValue: 'en' })
      )
    })

    await waitFor(() => expect(document.documentElement.lang).toBe('en'))
  })
})
