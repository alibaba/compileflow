import { describe, expect, it } from 'vitest'

import { validateXmlInput } from '../xmlInputValidation'

describe('validateXmlInput', () => {
  it('preserves valid XML including supplementary Unicode characters', () => {
    const xml = '<definitions name="flow-\u{1F680}" />'

    expect(validateXmlInput(xml)).toEqual({
      success: true,
      data: xml,
    })
  })

  it.each(['UTF-8', 'utf8', 'unicode-1-1-utf-8'])(
    'preserves an explicit UTF-8 declaration (%s)',
    (encoding) => {
      const xml = `<?xml version="1.0" encoding="${encoding}"?><bpm name="支付😀"/>`
      expect(validateXmlInput(xml)).toEqual({ success: true, data: xml })
    }
  )

  it.each(['ISO-8859-1', 'UTF-16', 'windows-1252'])(
    'rejects a conflicting XML encoding declaration (%s)',
    (encoding) => {
      const xml = `<?xml version="1.0" encoding="${encoding}"?><bpm name="支付😀"/>`
      expect(validateXmlInput(xml)).toMatchObject({
        success: false,
        error: { code: 'INVALID_XML_ENCODING' },
      })
    }
  )

  it('rejects declarations that can introduce external or expanded entities', () => {
    const xml =
      '<!DOCTYPE definitions [<!ENTITY secret SYSTEM "file:///etc/passwd">]><definitions />'

    expect(validateXmlInput(xml)).toMatchObject({
      success: false,
      error: { code: 'DOCTYPE_FORBIDDEN' },
    })
  })

  it.each([
    ['CDATA', '<script><![CDATA[return "<!DOCTYPE result>";]]></script>'],
    ['comment', '<!-- <!DOCTYPE definitions [<!ENTITY value "literal">]> --><definitions />'],
    ['processing instruction', '<?description <!ENTITY value "literal">?><definitions />'],
  ])('preserves declaration-like text inside %s', (_kind, xml) => {
    expect(validateXmlInput(xml)).toEqual({ success: true, data: xml })
  })

  it('continues checking declarations after inert XML content', () => {
    const xml = '<!-- <!DOCTYPE literal> --><?note safe?><!DOCTYPE definitions><definitions />'
    expect(validateXmlInput(xml)).toMatchObject({
      success: false,
      error: { code: 'DOCTYPE_FORBIDDEN' },
    })
    expect(
      validateXmlInput('<?note safe?><!ENTITY value "expanded"><definitions />')
    ).toMatchObject({
      success: false,
      error: { code: 'ENTITY_FORBIDDEN' },
    })
  })

  it('rejects invalid XML 1.0 characters instead of silently changing the definition', () => {
    expect(validateXmlInput('<definitions>\u0000</definitions>')).toMatchObject({
      success: false,
      error: { code: 'INVALID_XML_CHARACTER' },
    })
  })

  it('enforces the payload limit in UTF-8 bytes', () => {
    const xml = `<!--${'\u4E2D'.repeat(3_495_253)}-->`

    expect(xml.length).toBeLessThan(10 * 1024 * 1024)
    expect(validateXmlInput(xml)).toMatchObject({
      success: false,
      error: { code: 'XML_TOO_LARGE' },
    })
  })
})
