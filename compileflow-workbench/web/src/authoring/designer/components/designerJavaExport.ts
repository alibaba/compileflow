import { requireObjectJson } from '@/shared/api/executionJson'
import { readUtf8File } from '@/shared/fileText'
import { jsonTokens, validTokens } from '@/shared/flowRunnerJson'
import { createRandomUuid } from '@/shared/identifiers'
import { diagnosticNodeId } from '@/shared/navigation/publicationDiagnostic'
import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'

import { serializeEditorProcess } from '../store/editorSlice'
import { validateDesignerProcess } from '../validation/designerProcessValidation'
import { isValidProcessCode } from '../validation/processCallReference'

type ExportIssue = 'invalidCode' | 'invalidProcess' | 'invalidXml' | 'tooLarge'

interface JavaSource {
  type: 'BPMN' | 'TBBPM'
  code: string
  file: Blob
  warnings: number
  params: string[]
  returns: string[]
}

/** Read the same immutable model and XML as Save, never a delayed projection or raw XML buffer. */
export function prepareJavaSource(
  flow: UnifiedProcessDefinition
): { issue: ExportIssue } | JavaSource {
  if (!isValidProcessCode(flow.code)) return { issue: 'invalidCode' }
  if (flow.type !== 'BPMN' && flow.type !== 'TBBPM') return { issue: 'invalidProcess' }
  const validation = validateDesignerProcess(flow)
  if (!validation.valid) return { issue: 'invalidProcess' }
  const { xml, error } = serializeEditorProcess(flow)
  if (error || !xml) return { issue: 'invalidXml' }
  const file = new Blob([xml], { type: 'application/xml;charset=utf-8' })
  // FlowRunner uses the default ProcessDefinitionConfig UTF-8 byte limit.
  if (file.size > 4 * 1024 * 1024) return { issue: 'tooLarge' }
  return {
    type: flow.type,
    code: flow.code,
    file,
    warnings: validation.warningCount,
    params: (flow.variables ?? []).filter((v) => v.inOutType === 'param').map((v) => v.name),
    returns: (flow.variables ?? []).filter((v) => v.inOutType === 'return').map((v) => v.name),
  }
}

function downloadFile(filename: string, file: Blob) {
  const anchor = document.createElement('a')
  const url = URL.createObjectURL(file)
  try {
    anchor.href = url
    anchor.download = filename
    document.body.appendChild(anchor)
    anchor.click()
  } finally {
    anchor.remove()
    // Give the browser a turn to consume the object URL before releasing it.
    window.setTimeout(() => URL.revokeObjectURL(url), 1000)
  }
}

// Give each click a new path. Browsers otherwise append "(1)" while the shell reads an old file.
const downloadId = () => createRandomUuid().replace(/-/g, '').slice(-16)

export function downloadJavaSource(source: JavaSource) {
  const filename =
    'flow-' + source.code + '-' + downloadId() + (source.type === 'TBBPM' ? '.bpm' : '.bpmn')
  downloadFile(filename, source.file)
  const args = source.type + ' ' + source.code + ' "$HOME/Downloads/' + filename + '"'
  return {
    filename,
    check: './cf check ' + args,
    run: './cf run ' + args,
    test: './cf test ' + args,
  }
}

export type DownloadedJavaSource = ReturnType<typeof downloadJavaSource> & { source: JavaSource }

export type JavaCaseSource = DownloadedJavaSource | { source: JavaSource }

export function downloadJavaCases(xml: ReturnType<typeof downloadJavaSource>, file: Blob) {
  const filename = xml.filename + '.' + downloadId() + '.cases.json'
  downloadFile(filename, file)
  return { filename, command: xml.test + ' --cases "$HOME/Downloads/' + filename + '"' }
}

export function javaReportCommand(download: ReturnType<typeof downloadJavaCases>) {
  return (
    download.command + ' --junit --bind-inputs > "$HOME/Downloads/' + download.filename + '.xml"'
  )
}

export function runWithInput(command: string, input: string, params: string[]): string | null {
  if (!input.trim()) return command
  try {
    const json = requireObjectJson(input)
    if (!validTokens(json, params)) return null
    // Raw line breaks/tabs occur only outside strings in valid JSON. JSON Unicode escapes
    // keep quotes and non-printing characters out of the single-quoted Bash argument.
    const quoted = json
      .trim()
      .replace(/[\r\n\t]/g, '')
      .replace(
        /['\u007f-\uffff]/g,
        (character) => '\\u' + character.charCodeAt(0).toString(16).padStart(4, '0')
      )
    return command + " --input '" + quoted + "'"
  } catch {
    return null
  }
}

export interface JavaCase {
  name: string
  input: string
  expected: string
}

export interface JavaSuite {
  cases: JavaCase[]
  file: Blob
}

export const maxJavaCases = 256
const maxCaseBytes = 1024 * 1024
export type CaseIssue =
  'caseCount' | 'invalidName' | 'invalidInput' | 'invalidExpected' | 'casesTooLarge'

function caseObject(text: string, params?: string[]) {
  try {
    // The cases array and its containing case object use two nesting levels.
    return validTokens(requireObjectJson(text), params, 2)
  } catch {
    return false
  }
}

function caseFile(data: BlobPart) {
  return new Blob([data], { type: 'application/json;charset=utf-8' })
}

function serializeCases(cases: JavaCase[]) {
  const rows = cases.map(
    ({ name, input, expected }) =>
      '{"name":' +
      JSON.stringify(name) +
      ',"input":' +
      input.trim() +
      ',"expected":' +
      expected.trim() +
      '}'
  )
  const file = caseFile('[\n  ' + rows.join(',\n  ') + '\n]\n')
  // Deleting a row from a compact file near the size limit must still fit. Remove only
  // our own optional whitespace, leaving all user-provided JSON tokens intact.
  return file.size <= maxCaseBytes ? file : caseFile('[' + rows.join(',') + ']')
}

function validateSuite(
  entries: JavaCase[],
  params: string[],
  original?: Blob
): JavaSuite | { issue: CaseIssue } {
  if (entries.length < 1 || entries.length > maxJavaCases) return { issue: 'caseCount' }
  const names = new Set<string>()
  const cases: JavaCase[] = []
  for (const entry of entries) {
    // Reject hidden control characters, including separators removed by Java String.strip.
    const name = entry.name.trim()
    if (!name || /\p{Cc}/u.test(name) || names.has(name)) return { issue: 'invalidName' }
    names.add(name)
    const input = entry.input.trim() ? entry.input : '{}'
    const expected = entry.expected
    if (!caseObject(input, params)) return { issue: 'invalidInput' }
    if (!caseObject(expected)) return { issue: 'invalidExpected' }
    cases.push({ name, input, expected })
  }
  const file = original ?? serializeCases(cases)
  return file.size > maxCaseBytes ? { issue: 'casesTooLarge' } : { cases, file }
}

/** Validate the exact artifact on confirmation, before replacing any saved cases. */
export function prepareJavaCases(entries: JavaCase[], params: string[]) {
  return validateSuite(entries, params)
}

// After shape validation, each case object contains exactly two object values.
// Slice their source in property order so a round trip never converts numbers through JS.
function* caseValues(text: string) {
  let depth = 0
  let start = 0
  for (const token of text.matchAll(jsonTokens)) {
    if (token[0] === '{' && ++depth === 2) start = token.index!
    if (token[0] === '}' && --depth === 1) yield text.slice(start, token.index! + 1)
  }
}

function isObject(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
}

function readCase(row: unknown, values: ReturnType<typeof caseValues>): JavaCase | null {
  if (
    !isObject(row) ||
    typeof row.name !== 'string' ||
    !isObject(row.input) ||
    !isObject(row.expected)
  )
    return null
  const keys = Object.keys(row)
  if (keys.length !== 3) return null
  const first = values.next().value
  const second = values.next().value
  if (!first || !second) return null
  return keys.indexOf('input') < keys.indexOf('expected')
    ? { name: row.name, input: first, expected: second }
    : { name: row.name, input: second, expected: first }
}

export async function importJavaCases(
  file: File,
  existing: JavaCase[],
  params: string[]
): Promise<JavaSuite | { issue: CaseIssue | 'invalidCases' }> {
  const invalid = { issue: 'invalidCases' } as const
  if (file.size > maxCaseBytes) return { issue: 'casesTooLarge' }
  if (!file.name.toLowerCase().endsWith('.cases.json')) return invalid
  try {
    // Keep the bytes we actually validated, even if the selected file is overwritten on disk.
    const original = caseFile(await file.arrayBuffer())
    const text = await readUtf8File(original)
    const rows: unknown = JSON.parse(text)
    if (!Array.isArray(rows)) return invalid
    if (!rows.length || rows.length + existing.length > maxJavaCases) return { issue: 'caseCount' }
    if (!validTokens(text)) return invalid
    const entries = existing.slice()
    const values = caseValues(text)
    for (const row of rows) {
      const item = readCase(row, values)
      if (!item) return invalid
      entries.push(item)
    }
    // A report binds the entire file including line endings, key order and spacing. Only
    // combine or rewrite those bytes when the designer actually changes the case list.
    return validateSuite(entries, params, existing.length ? undefined : original)
  } catch {
    return invalid
  }
}

export function diagnosticNode(text: string, flow: UnifiedProcessDefinition) {
  const id = diagnosticNodeId(
    /^(?:(?:LINT|RUNTIME_CHECK) FAIL [A-Za-z0-9_]+ )?node=([^ ]+)(?: .*)?$/.exec(text.trim())?.[1]
  )
  return id && flow.nodes.some((node) => node.id === id) ? id : null
}
