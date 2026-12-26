import { act, fireEvent, screen, within } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import i18n from '@/shared/i18n'
import { renderWithAntd as render } from '@/test/renderWithAntd'

import { DesignerJavaCases } from '../DesignerJavaCases'
import * as javaExport from '../designerJavaExport'
import { type JavaReport, readJavaReport } from '../designerJavaReport'

vi.mock('../designerJavaReport', () => ({ readJavaReport: vi.fn() }))

function source(filename: string): javaExport.DownloadedJavaSource {
  return {
    filename,
    run: 'run',
    check: 'check',
    test: './cf test TBBPM hello "$HOME/Downloads/' + filename + '"',
    source: {
      type: 'TBBPM',
      code: 'hello',
      file: new Blob(['<bpm code="hello"/>']),
      params: ['name'],
      returns: ['message'],
      warnings: 0,
    },
  }
}

const first = { name: 'First', input: { name: 'Lee' }, expected: { message: 'Hello Lee' } }
const second = { name: 'Default', input: {}, expected: { message: 'Hello World' } }
const pass = { compiled: 'PASS', interpreted: 'PASS' } as const
const successful: JavaReport = { results: [pass, pass] }
const reader = vi.mocked(readJavaReport)
const click = (name: string) => fireEvent.click(screen.getByRole('button', { name }))
const toggle = () =>
  fireEvent.click(screen.getByRole('checkbox', { name: 'Save and import report' }))
const result = () => screen.queryByText(/^Passed \d+ \/ \d+$/)
const append = (rows: unknown[]) =>
  fireEvent.change(screen.getByLabelText('Append cases from file'), {
    target: { files: [new File([JSON.stringify(rows)], 'suite.cases.json')] },
  })
const upload = (file = new File(['report'], 'suite.xml')) =>
  fireEvent.change(screen.getByLabelText('Import test report'), { target: { files: [file] } })

async function start() {
  const xml = source('hello.bpm')
  const view = render(<DesignerJavaCases xml={xml} currentInput="" />)
  append([first, second])
  await screen.findByText('Default')
  click('Download cases')
  toggle()
  return { xml, view }
}

describe('Local Java test report import', () => {
  const clipboard = Object.getOwnPropertyDescriptor(navigator, 'clipboard')
  beforeEach(async () => {
    await i18n.changeLanguage('en')
    Reflect.deleteProperty(navigator, 'clipboard')
    vi.stubGlobal('URL', { createObjectURL: () => 'blob:cases', revokeObjectURL: vi.fn() })
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined)
    vi.spyOn(javaExport, 'downloadJavaCases')
  })
  afterEach(() => {
    reader.mockReset()
    vi.restoreAllMocks()
    vi.unstubAllGlobals()
    if (clipboard) Object.defineProperty(navigator, 'clipboard', clipboard)
  })

  it('offers one command at a time and binds the report to the exact downloaded XML and case data', async () => {
    const { xml } = await start()
    const save = vi.mocked(javaExport.downloadJavaCases)
    const { filename, command } = save.mock.results[0].value
    expect(screen.queryByRole('textbox', { name: 'Copy test command' })).toBeNull()
    expect(screen.getByRole('textbox', { name: 'Copy report command' })).toHaveValue(
      command + ' --junit --bind-inputs > "$HOME/Downloads/' + filename + '.xml"'
    )
    const file = new File(['report'], 'suite.xml')
    reader.mockResolvedValueOnce(successful)
    upload(file)
    await screen.findByText('Passed 2 / 2')
    expect(reader).toHaveBeenCalledTimes(1)
    const [report, actual, suite] = reader.mock.calls[0]
    expect(report).toBe(file)
    expect(actual.file).toBe(xml.source.file)
    expect(actual).toMatchObject({ type: 'TBBPM', code: 'hello' })
    expect(suite.file).toBe(save.mock.calls[0][1])
    expect(screen.queryByRole('checkbox', { name: 'Hide passed cases' })).toBeNull()
    toggle()
    expect(result()).toBeNull()
    expect(screen.queryByLabelText('Import test report')).toBeNull()
    expect(screen.getByRole('textbox', { name: 'Copy test command' })).toHaveValue(command)
  })

  it('keeps the original index and case input when editing a filtered failure', async () => {
    await start()
    reader.mockResolvedValueOnce({
      results: [pass, { compiled: 'PASS', interpreted: 'OUTPUT_MISMATCH' }],
    })
    upload()
    await screen.findByText('Passed 1 / 2')
    fireEvent.click(screen.getByRole('checkbox', { name: 'Hide passed cases' }))
    const row = screen.getByRole('listitem')
    expect(row).toHaveAttribute('value', '2')
    expect(row).toHaveTextContent('Default')
    expect(row).toHaveTextContent('Compiled · Passed')
    expect(row).toHaveTextContent('Interpreted · Output mismatch')
    expect(screen.queryByText(JSON.stringify(second.expected))).toBeNull()
    click('Inspect case')
    const detail = screen.getByRole('region', { name: second.name })
    expect(detail).toHaveFocus()
    expect(detail).toHaveTextContent(/report omits actual output/)
    expect(detail).toHaveTextContent(JSON.stringify(second.expected))
    expect(detail).toHaveTextContent('{}')
    expect(detail).not.toHaveTextContent('Lee')
    fireEvent.click(within(detail).getByRole('button', { name: 'Close' }))
    expect(screen.getByRole('button', { name: 'Inspect case' })).toHaveFocus()
    expect(screen.queryByRole('region')).toBeNull()
    expect(screen.getByRole('listitem')).toBe(row)
    expect(result()).toHaveTextContent('Passed 1 / 2')
    fireEvent.click(within(row).getByRole('button', { name: 'Edit' }))
    const field = screen.getByRole('textbox', { name: /Full expected output/ })
    expect(field).toHaveValue(JSON.stringify(second.expected))
    fireEvent.change(field, { target: { value: '{"message":"Hi World"}' } })
    click('Confirm and update')
    expect(result()).toBeNull()
    expect(screen.queryByText('Interpreted · Output mismatch')).toBeNull()
    expect(screen.queryByLabelText('Save and import report')).toBeNull()
    click('Download cases')
    const saved = vi.mocked(javaExport.downloadJavaCases).mock.calls[1][1]
    expect(JSON.parse(await saved.text())).toEqual([
      first,
      { ...second, expected: { message: 'Hi World' } },
    ])
  })

  it('checks saved files without a download and carries edits into a fresh test', async () => {
    const xml = source('hello.bpm')
    const view = render(<DesignerJavaCases xml={{ source: xml.source }} currentInput={null} />)
    const choose = () =>
      fireEvent.change(screen.getByLabelText('Choose original cases'), {
        target: { files: [new File([JSON.stringify([first, second])], 'original.cases.json')] },
      })
    expect(screen.queryByLabelText('Import test report')).toBeNull()
    choose()
    await screen.findByText('First')
    reader.mockResolvedValueOnce({
      results: [{ compiled: 'TRIGGER', interpreted: 'EXECUTION_FAILED' }, pass],
    })
    upload()
    await screen.findByText('Passed 1 / 2')
    expect(javaExport.downloadJavaCases).not.toHaveBeenCalled()
    expect(reader.mock.calls[0][1].file).toBe(xml.source.file)
    expect(screen.queryByRole('button', { name: 'Download cases' })).toBeNull()
    click('Inspect case')
    const details = screen.getByRole('region', { name: first.name })
    expect(details).toHaveTextContent(JSON.stringify(first.input))
    expect(details).toHaveTextContent(/wait node/)
    expect(details).toHaveTextContent(/external writes/)
    click('Clear cases')
    expect(result()).toBeNull()
    expect(screen.queryByRole('region')).toBeNull()
    expect(screen.queryByLabelText('Import test report')).toBeNull()
    choose()
    await screen.findByText('First')
    fireEvent.click(screen.getAllByRole('button', { name: 'Edit' })[0])
    fireEvent.change(screen.getByRole('textbox', { name: /Full expected output/ }), {
      target: { value: '{"message":"Welcome Lee"}' },
    })
    click('Confirm and update')
    reader.mockResolvedValueOnce({ issue: 'differentCases' })
    upload()
    await screen.findByText(/does not match these cases/)
    view.rerender(<DesignerJavaCases xml={xml} currentInput="" />)
    expect(screen.queryByText(/does not match these cases/)).toBeNull()
    expect(screen.queryByLabelText('Import test report')).toBeNull()
    click('Download cases')
    const saved = vi.mocked(javaExport.downloadJavaCases).mock.calls[0][1]
    expect(JSON.parse(await saved.text())).toEqual([
      { ...first, expected: { message: 'Welcome Lee' } },
      second,
    ])
  })

  it('clears any previous success before checking a replacement and reports each distinct issue', async () => {
    await start()
    reader.mockResolvedValueOnce(successful)
    upload()
    await screen.findByText('Passed 2 / 2')
    for (const [issue, message] of [
      ['differentXml', /does not match this flow XML/],
      ['differentCases', /does not match these cases/],
      ['invalidReport', /Cannot read this test report/],
      ['digestUnavailable', /cannot check file digests/],
    ] as const) {
      reader.mockResolvedValueOnce({ issue })
      upload()
      expect(result()).toBeNull()
      await screen.findByText(message)
      expect(screen.getAllByRole('listitem')).toHaveLength(2)
    }
  })

  it('accepts only the most recent selection and keeps blocked modes distinct', async () => {
    await start()
    let finish!: () => void
    reader.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finish = () => resolve(successful)
        })
    )
    upload()
    const blocked = { compiled: 'PREFLIGHT_FAILED', interpreted: 'NOT_RUN' } as const
    reader.mockResolvedValueOnce({ results: [blocked, blocked] })
    upload()
    await screen.findByText('Passed 0 / 2')
    await act(async () => finish())
    expect(result()).toHaveTextContent('Passed 0 / 2')
    expect(screen.getAllByText('Compiled · Preflight failed')).toHaveLength(2)
    expect(screen.getAllByText('Interpreted · Not run')).toHaveLength(2)
  })

  it.each(['edit', 'append', 'delete', 'replace XML', 'download again', 'close'])(
    'ignores a late result on %s',
    async (action) => {
      const { view } = await start()
      let finish!: () => void
      reader.mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            finish = () => resolve(successful)
          })
      )
      upload()
      if (action === 'edit') {
        fireEvent.click(screen.getAllByRole('button', { name: 'Edit' })[0])
        click('Cancel')
      } else if (action === 'delete') {
        fireEvent.click(screen.getAllByRole('button', { name: 'Delete' })[0])
      } else if (action === 'append') {
        append([{ ...first, name: 'Appended' }])
        await screen.findByText('Appended')
      } else if (action === 'replace XML') {
        view.rerender(<DesignerJavaCases xml={source('changed.bpm')} currentInput="" />)
      } else if (action === 'download again') {
        click('Download cases')
      } else {
        view.unmount()
      }
      await act(async () => finish())
      expect(result()).toBeNull()
      expect(screen.queryByLabelText('Import test report')).toBeNull()
    }
  )
})
