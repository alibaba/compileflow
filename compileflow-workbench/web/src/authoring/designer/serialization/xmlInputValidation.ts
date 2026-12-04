export { validateXmlInput } from '@/shared/processes/xmlInputValidation'

/**
 * Reject character content that the model cannot retain before element-only parsing discards it.
 * XML layout whitespace is limited to tab, CR, LF and space; JavaScript trim also removes data.
 */
export function requireSupportedXmlText(
  root: Element,
  allowsText: (element: Element) => boolean
): void {
  const pending = [root]
  while (pending.length > 0) {
    const element = pending.pop()!
    // Text-bearing elements keep their existing dialect-specific content validation.
    if (allowsText(element)) continue
    for (const child of Array.from(element.childNodes)) {
      if (child.nodeType === Node.ELEMENT_NODE) {
        pending.push(child as Element)
      } else if (
        (child.nodeType === Node.TEXT_NODE || child.nodeType === Node.CDATA_SECTION_NODE) &&
        /[^\t\r\n ]/.test(child.nodeValue ?? '')
      ) {
        throw new Error(element.tagName + ' must not contain text')
      }
    }
  }
}
