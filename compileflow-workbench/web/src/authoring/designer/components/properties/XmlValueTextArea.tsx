import { Input } from 'antd'
import type { ComponentProps } from 'react'

type XmlValueProps = Omit<ComponentProps<typeof Input.TextArea>, 'value' | 'onChange'> & {
  value?: string
  onChange?: (value: string) => void
}

// A textarea exposes LF for CR, LF and CRLF. Map unchanged ranges back to the
// decoded XML string so an edit elsewhere does not rewrite a literal's bytes.
function rawOffset(raw: string, displayedOffset: number) {
  let position = 0
  for (let index = 0; index < displayedOffset; index++) {
    position += raw[position] === '\r' && raw[position + 1] === '\n' ? 2 : 1
  }
  return position
}

export function replaceXmlSelection(raw: string, start: number, end: number, insertion: string) {
  return raw.slice(0, rawOffset(raw, start)) + insertion + raw.slice(rawOffset(raw, end))
}

function editedValue(raw: string, display: string, next: string, caret: number) {
  if (raw === display) return next
  if (next === display) return raw
  let start = 0
  while (start < caret && display[start] === next[start]) start++
  let end = display.length
  let nextEnd = next.length
  while (end > start && nextEnd > caret && display[end - 1] === next[nextEnd - 1]) {
    end--
    nextEnd--
  }
  return replaceXmlSelection(raw, start, end, next.slice(start, nextEnd))
}

export function XmlValueTextArea({ value = '', onChange, ...props }: XmlValueProps) {
  const display = value.replace(/\r\n?/g, '\n')
  return (
    <Input.TextArea
      autoSize={{ minRows: 1, maxRows: 6 }}
      {...props}
      value={display}
      onChange={({ target }) =>
        onChange?.(editedValue(value, display, target.value, target.selectionStart))
      }
    />
  )
}
