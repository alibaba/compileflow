// @ts-expect-error Monaco publishes its browser sanitizer without TypeScript declarations.
import { safeSetInnerHtml, sanitizeHtml } from 'monaco-editor/base/browser/domSanitize.js'
import { describe, expect, it } from 'vitest'

describe('Monaco HTML sanitization', () => {
  it('preserves supported markup and safe links', () => {
    const container = document.createElement('div')
    const markup =
      '<strong>Hello</strong> <em>world</em> <a href="https://example.test/help">Help</a>'

    safeSetInnerHtml(container, markup)

    expect(container.querySelector('strong')?.textContent).toBe('Hello')
    expect(container.querySelector('em')?.textContent).toBe('world')
    expect(container.querySelector('a')?.getAttribute('href')).toBe('https://example.test/help')
    expect(String(sanitizeHtml(markup))).toContain('<strong>Hello</strong>')
  })

  it('removes scripts, event handlers, and executable URL schemes', () => {
    const container = document.createElement('div')
    const markup =
      '<script>alert(1)</script>' +
      '<a href="javascript:alert(2)" onclick="alert(3)">Link</a>' +
      '<img src="https://example.test/image.png" onerror="alert(4)">'

    safeSetInnerHtml(container, markup)

    expect(container.querySelector('script')).toBeNull()
    expect(container.querySelector('a')?.hasAttribute('href')).toBe(false)
    expect(container.querySelector('[onclick], [onerror]')).toBeNull()
    expect(container.querySelector('img')?.getAttribute('src')).toBe(
      'https://example.test/image.png'
    )
    const sanitized = String(sanitizeHtml(markup))
    expect(sanitized).not.toMatch(/<script|onclick|onerror|javascript:/i)
    expect(sanitized).toContain('Link')
  })
})
