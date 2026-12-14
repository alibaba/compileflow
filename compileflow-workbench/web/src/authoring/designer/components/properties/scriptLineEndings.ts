import type { editor } from 'monaco-editor'

const lineBreak = /\r\n?|\n/g

export function scriptDisplayText(raw: string) {
  return raw.replace(/\r\n?/g, '\n')
}

// Monaco has a single EOL per model. Keep just the separators for XML sources
// with CR, sharing them across text-only edits. Alternative version IDs follow
// local undo/redo, including restoration of a deleted line break.
export class ScriptLineEndings {
  private current: string[] | undefined
  private readonly versions = new Map<number, string[]>()

  reset(raw: string, version: number) {
    this.versions.clear()
    this.current = raw.includes('\r') ? (raw.match(lineBreak) ?? []) : undefined
    if (this.current) this.versions.set(version, this.current)
  }

  apply(text: string, event: editor.IModelContentChangedEvent, version: number) {
    if (!this.current) return text
    const previous = this.versions.get(version)
    if (previous) {
      this.current = previous
    } else {
      // Monaco reports simultaneous changes in descending document order.
      for (const change of event.changes) {
        const { startLineNumber, endLineNumber } = change.range
        const inserted = change.text.match(lineBreak)
        if (startLineNumber === endLineNumber && !inserted) continue
        this.current = this.current
          .slice(0, startLineNumber - 1)
          .concat(inserted ?? [], this.current.slice(endLineNumber - 1))
      }
      this.versions.set(version, this.current)
    }
    const endings = this.current
    let index = 0
    return text.replace(lineBreak, (separator) => endings[index++] ?? separator)
  }
}

// A textarea exposes LF even when the stored XML uses mixed line endings.
// Keep separators outside the edited range until the Monaco model takes over.
export function applyPlainScriptEdit(raw: string, next: string): string {
  if (!raw.includes('\r')) return next
  const before = scriptDisplayText(raw)
  let start = 0
  while (start < before.length && before[start] === next[start]) start++
  let end = before.length
  let nextEnd = next.length
  while (end > start && nextEnd > start && before[end - 1] === next[nextEnd - 1]) {
    end--
    nextEnd--
  }
  const rawOffset = (index: number) => {
    let offset = 0
    for (let i = 0; i < index; i++) {
      offset += raw[offset] === '\r' && raw[offset + 1] === '\n' ? 2 : 1
    }
    return offset
  }
  return raw.slice(0, rawOffset(start)) + next.slice(start, nextEnd) + raw.slice(rawOffset(end))
}
