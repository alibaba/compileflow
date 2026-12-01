type XmlInputValidationResult =
  | { success: true; data: string; error?: never; warnings?: never }
  | { success: false; data?: never; error: { code: string; message: string }; warnings?: never }

export function validateXmlInput(xml: string): XmlInputValidationResult {
  if (!xml || typeof xml !== 'string') {
    return {
      success: false,
      error: { code: 'INVALID_INPUT', message: 'XML input must be a non-empty string' },
    }
  }

  const MAX_XML_SIZE = 10 * 1024 * 1024
  const xmlSize = new TextEncoder().encode(xml).byteLength
  if (xmlSize > MAX_XML_SIZE) {
    return {
      success: false,
      error: {
        code: 'XML_TOO_LARGE',
        message: `XML size ${xmlSize} bytes exceeds limit ${MAX_XML_SIZE} bytes`,
      },
    }
  }

  for (const char of xml) {
    const codePoint = char.codePointAt(0)
    if (codePoint === undefined || !isXml10Character(codePoint)) {
      return {
        success: false,
        error: {
          code: 'INVALID_XML_CHARACTER',
          message: `XML contains an invalid XML 1.0 character at code point U+${codePoint?.toString(16).toUpperCase() ?? 'UNKNOWN'}`,
        },
      }
    }
  }

  if (hasConflictingEncoding(xml)) {
    return {
      success: false,
      error: {
        code: 'INVALID_XML_ENCODING',
        message: 'Flow XML must declare UTF-8 encoding or omit the encoding declaration',
      },
    }
  }

  const declaration = findForbiddenDeclaration(xml)
  if (declaration) {
    return {
      success: false,
      error: {
        code: declaration === 'DOCTYPE' ? 'DOCTYPE_FORBIDDEN' : 'ENTITY_FORBIDDEN',
        message: `${declaration} declarations are not allowed in flow XML`,
      },
    }
  }

  return { success: true, data: xml }
}

// The browser's string-based DOM parser does not enforce byte encoding declarations.
function hasConflictingEncoding(xml: string): boolean {
  const declaration = /^\uFEFF?<\?xml[ \t\r\n]+([^?]*)\?>/.exec(xml)?.[1]
  if (!declaration) return false
  const encoding =
    /(?:^|[ \t\r\n])encoding[ \t\r\n]*=[ \t\r\n]*(["'])([A-Za-z][A-Za-z0-9._-]*)\1/.exec(
      declaration
    )?.[2]
  return (
    encoding !== undefined &&
    !['utf-8', 'utf8', 'unicode-1-1-utf-8'].includes(encoding.toLowerCase())
  )
}

function findForbiddenDeclaration(xml: string): 'DOCTYPE' | 'ENTITY' | undefined {
  let offset = 0
  while (offset < xml.length) {
    const start = xml.indexOf('<', offset)
    if (start < 0) return undefined

    // These regions contain text, never declarations. The dialect parser rejects
    // unterminated regions; preflight must not reinterpret their content as markup.
    const terminator = xml.startsWith('<!--', start)
      ? '-->'
      : xml.startsWith('<![CDATA[', start)
        ? ']]>'
        : xml.startsWith('<?', start)
          ? '?>'
          : undefined
    if (terminator) {
      const end = xml.indexOf(terminator, start + 2)
      if (end < 0) return undefined
      offset = end + terminator.length
      continue
    }

    const prefix = xml.slice(start, start + 9).toUpperCase()
    if (prefix.startsWith('<!DOCTYPE')) return 'DOCTYPE'
    if (prefix.startsWith('<!ENTITY')) return 'ENTITY'
    offset = start + 1
  }
  return undefined
}

function isXml10Character(codePoint: number): boolean {
  return (
    codePoint === 0x09 ||
    codePoint === 0x0a ||
    codePoint === 0x0d ||
    (codePoint >= 0x20 && codePoint <= 0xd7ff) ||
    (codePoint >= 0xe000 && codePoint <= 0xfffd) ||
    (codePoint >= 0x10000 && codePoint <= 0x10ffff)
  )
}
