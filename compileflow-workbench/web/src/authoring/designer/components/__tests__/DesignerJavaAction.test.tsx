import { act, fireEvent, screen } from '@testing-library/react'
import { Provider } from 'react-redux'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { useAppSelector } from '@/app/hooks'
import { store } from '@/app/store'
import { findBuiltInExample } from '@/shared/api/builtInExamples'
import i18n from '@/shared/i18n'
import { parseTbbpmXml } from '@/shared/processes/serialization/tbbpmXmlCodec'
import { renderWithAntd as render } from '@/test/renderWithAntd'

import {
  loadProcess,
  replaceImportedProcess,
  saveProcess,
  updateProcessInfo,
} from '../../store/editorSlice'
import { setPendingFieldDraft } from '../../store/uiSlice'
import { DesignerJavaAction } from '../DesignerJavaAction'
import * as javaExport from '../designerJavaExport'

// Load the real highlighter before measuring the dialog interactions. Playwright covers cold imports.
import '../DesignerJavaGuide'

vi.mock('@/shared/contexts/ThemeContext', () => ({ useTheme: () => ({ theme: 'light' }) }))

const request = 'edit-current-flow'
const validate = vi.fn()

function Subject({ dirtyXml = false, blocked = false }) {
  const editor = useAppSelector((state) => state.editor.present)
  return (
    <DesignerJavaAction
      key={editor.documentRequestId}
      flow={editor.currentProcess!}
      dirtyXml={dirtyXml}
      blocked={blocked}
      graph={null}
      onValidate={validate}
    />
  )
}

function open(props = {}) {
  render(
    <Provider store={store}>
      <Subject {...props} />
    </Provider>
  )
  fireEvent.click(screen.getByRole('button', { name: 'Local Java' }))
}

const download = () => screen.queryByRole('button', { name: 'Download current XML' })
const click = (name: string) => fireEvent.click(screen.getByRole('button', { name }))
const fill = (name: string | RegExp, value: string) =>
  fireEvent.change(screen.getByRole('textbox', { name }), { target: { value } })
const xml = (filename: string) => ({
  filename,
  check: 'check',
  run: 'run',
  test: 'test ' + filename,
})

async function startCases() {
  open()
  fireEvent.click(
    await screen.findByRole('button', { name: 'Download current XML' }, { timeout: 5000 })
  )
  fill(/Optional JSON inputs/, '{"name":"Alice"}')
  click('Add case from this input')
  fill('Case name', 'private case')
  fill(/Full expected output/, '{"message":"Hello, Alice"}')
  click('Confirm and add')
}

describe('Standalone designer Java command availability', () => {
  const clipboard = Object.getOwnPropertyDescriptor(navigator, 'clipboard')
  afterEach(() => {
    vi.restoreAllMocks()
    if (clipboard) Object.defineProperty(navigator, 'clipboard', clipboard)
    else Reflect.deleteProperty(navigator, 'clipboard')
  })
  beforeEach(async () => {
    Object.defineProperty(navigator, 'clipboard', {
      configurable: true,
      value: { writeText: vi.fn() },
    })
    await i18n.changeLanguage('en')
    const flow = parseTbbpmXml(findBuiltInExample('learn.tbbpm.greeting')!.code).data!
    store.dispatch(loadProcess.pending(request, flow.id))
    store.dispatch(loadProcess.fulfilled({ flow, revision: 'r1', warnings: [] }, request, flow.id))
    store.dispatch(
      setPendingFieldDraft({ ownerId: 'name', documentRequestId: request, pending: false })
    )
  })

  it('sends incomplete flows back to validation rather than offering an invalid file', async () => {
    store.dispatch(
      replaceImportedProcess({
        xml: '<bpm code="broken"><start id="only"/></bpm>',
        type: 'TBBPM',
        documentRequestId: request,
      })
    )
    open()
    fireEvent.click(
      await screen.findByRole('button', { name: 'Show validation results' }, { timeout: 5000 })
    )
    expect(validate).toHaveBeenCalledTimes(1)
    expect(download()).toBeNull()
  })

  it('preserves pending field edits without offering commands for old content', async () => {
    store.dispatch(
      setPendingFieldDraft({ ownerId: 'name', documentRequestId: request, pending: true })
    )
    open()
    expect(await screen.findByText(/Finish editing the pending fields/)).toBeInTheDocument()
    expect(download()).toBeNull()
  })

  it.each([{ dirtyXml: true }, { blocked: true }])(
    'blocks a pending XML or conflicting document %j',
    async (props) => {
      open(props)
      expect(await screen.findByRole('alert')).toBeInTheDocument()
      expect(download()).toBeNull()
    }
  )

  it('keeps the same commands through metadata-only saves but removes them on a content mutation', async () => {
    const file = { filename: 'a.bpm', check: 'check', run: 'run', test: 'test' }
    vi.spyOn(javaExport, 'downloadJavaSource').mockReturnValueOnce(file)
    open()
    fireEvent.click(
      await screen.findByRole('button', { name: 'Download current XML' }, { timeout: 5000 })
    )
    expect(screen.getByRole('button', { name: 'Copy check command' })).toBeInTheDocument()
    act(() => {
      const { currentProcess, changeToken } = store.getState().editor.present
      store.dispatch(saveProcess.pending('save', undefined))
      store.dispatch(
        saveProcess.fulfilled(
          {
            id: currentProcess!.id,
            localRevision: 'r2',
            operateRevision: null,
            updatedAt: Date.now(),
            savedChangeToken: changeToken,
            documentRequestId: request,
          },
          'save',
          undefined
        )
      )
    })
    expect(screen.getByText('a.bpm')).toBeInTheDocument()
    act(() => {
      store.dispatch(updateProcessInfo({ name: 'New contents' }))
    })
    expect(await screen.findByText(/document changed/)).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Copy check command' })).toBeNull()
    expect(download()).toBeNull()
  })

  it('clears previously offered commands after a subsequent download fails', async () => {
    vi.spyOn(javaExport, 'downloadJavaSource')
      .mockReturnValueOnce({ filename: 'ok.bpm', check: 'check', run: 'run', test: 'test' })
      .mockImplementationOnce(() => {
        throw new Error('download failed')
      })
    open()
    fireEvent.click(
      await screen.findByRole('button', { name: 'Download current XML' }, { timeout: 5000 })
    )
    expect(screen.getByRole('button', { name: 'Copy run command' })).toBeInTheDocument()
    fireEvent.click(download()!)
    expect(screen.getByText(/download could not start/)).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Copy run command' })).toBeNull()
  })

  it('replaces edited expectations, isolates XML versions and drops stale commands on failure or delete', async () => {
    Reflect.deleteProperty(navigator, 'clipboard')
    vi.spyOn(javaExport, 'downloadJavaSource')
      .mockReturnValueOnce(xml('a.bpm'))
      .mockReturnValueOnce(xml('b.bpm'))
    const save = vi.spyOn(javaExport, 'downloadJavaCases').mockImplementation(({ filename }) => ({
      filename: filename + '.json',
      command: 'test ' + filename,
    }))
    const command = () => screen.queryByRole('textbox', { name: 'Copy test command' })
    await startCases()
    click('Download cases')
    expect(command()).toHaveValue('test a.bpm')
    click('Edit')
    expect(command()).toBeNull()
    expect(screen.getByRole('textbox', { name: /Case input/ })).toHaveValue('{"name":"Alice"}')
    fill(/Case input/, '{"name":"Lee"}')
    fill(/Full expected output/, '{"message":"Hello, Lee"}')
    click('Confirm and update')
    expect(command()).toBeNull()
    click('Download cases')
    const contents = await save.mock.calls[1][1].text()
    expect(JSON.parse(contents)).toEqual([
      { name: 'private case', input: { name: 'Lee' }, expected: { message: 'Hello, Lee' } },
    ])
    click('Download current XML')
    expect(command()).toBeNull()
    click('Download cases')
    expect(command()).toHaveValue('test b.bpm')
    save.mockImplementationOnce(() => {
      throw new Error('unavailable')
    })
    click('Download cases')
    expect(command()).toBeNull()
    expect(screen.getByText(/download could not start/)).toBeInTheDocument()
    click('Download cases')
    click('Delete')
    expect(command()).toBeNull()
    expect(screen.queryByRole('button', { name: 'Download cases' })).toBeNull()
  })

  it('does not persist case values or keep them when switching documents', async () => {
    const write = vi.spyOn(Storage.prototype, 'setItem')
    vi.spyOn(javaExport, 'downloadJavaSource').mockReturnValue(xml('a.bpm'))
    await startCases()
    click('Edit')
    fill('Case name', 'discard me')
    click('Cancel')
    expect(screen.getByText('private case')).toBeInTheDocument()
    expect(screen.queryByText('discard me')).toBeNull()
    act(() => {
      const flow = store.getState().editor.present.currentProcess!
      store.dispatch(loadProcess.pending('other-doc', flow.id))
      store.dispatch(
        loadProcess.fulfilled({ flow, revision: 'r2', warnings: [] }, 'other-doc', flow.id)
      )
    })
    expect(screen.queryByText('private case')).toBeNull()
    click('Local Java')
    click('Download current XML')
    expect(screen.queryByRole('button', { name: 'Download cases' })).toBeNull()
    expect(screen.getByRole('textbox', { name: /Optional JSON inputs/ })).toHaveValue('')
    expect(JSON.stringify(write.mock.calls)).not.toMatch(/private case|Alice|discard me/)
    expect(navigator.clipboard.writeText).not.toHaveBeenCalled()
  })

  const choose = (file: File) =>
    fireEvent.change(screen.getByLabelText('Append cases from file'), {
      target: { files: [file] },
    })
  const incoming = '{"name":"imported","input":{"name":"Lee"},"expected":{"message":"Hello, Lee"}}'
  it('preserves the last suite on any import error and only offers a new command for a complete append', async () => {
    vi.spyOn(javaExport, 'downloadJavaSource').mockReturnValue(xml('a.bpm'))
    const save = vi
      .spyOn(javaExport, 'downloadJavaCases')
      .mockReturnValue({ filename: 'cases.json', command: 'test a' })
    await startCases()
    click('Download cases')
    choose(
      new File(
        ['[' + incoming + ',{"name":"private case","input":{},"expected":{}}]'],
        'bad.cases.json'
      )
    )
    expect(await screen.findByText(/unique after trimming/)).toBeInTheDocument()
    expect(screen.queryByText('imported')).toBeNull()
    expect(screen.getByRole('button', { name: 'Copy test command' })).toBeInTheDocument()
    choose(new File(['[' + incoming + ']'], 'good.cases.json'))
    expect(await screen.findByText('imported')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Copy test command' })).toBeNull()
    click('Download cases')
    expect(JSON.parse(await save.mock.calls[1][1].text())).toEqual([
      { name: 'private case', input: { name: 'Alice' }, expected: { message: 'Hello, Alice' } },
      JSON.parse(incoming),
    ])
  })

  it.each(['edit', 'replace XML', 'close', 'switch'])(
    'discards an in-flight import on %s',
    async (action) => {
      vi.spyOn(javaExport, 'downloadJavaSource')
        .mockReturnValueOnce(xml('a.bpm'))
        .mockReturnValue(xml('b.bpm'))
      await startCases()
      const file = new File(['[' + incoming + ']'], 'late.cases.json')
      const bytes = await file.arrayBuffer()
      let finish!: () => void
      vi.spyOn(file, 'arrayBuffer').mockImplementation(
        () =>
          new Promise((resolve) => {
            finish = () => resolve(bytes)
          })
      )
      choose(file)
      if (action === 'edit') {
        click('Edit')
        fill('Case name', 'my draft')
        expect(screen.queryByLabelText('Append cases from file')).toBeNull()
      } else if (action === 'replace XML') {
        click('Download current XML')
      } else {
        if (action === 'close') fireEvent.click(screen.getByRole('button', { name: /close|关闭/i }))
        else
          act(() => {
            const flow = store.getState().editor.present.currentProcess!
            store.dispatch(loadProcess.pending('next-doc', flow.id))
            store.dispatch(
              loadProcess.fulfilled({ flow, revision: 'r3', warnings: [] }, 'next-doc', flow.id)
            )
          })
        click('Local Java')
        click('Download current XML')
      }
      await act(async () => {
        finish()
      })
      if (action === 'edit') {
        expect(screen.getByRole('textbox', { name: 'Case name' })).toHaveValue('my draft')
        click('Cancel')
      }
      expect(screen.queryByText('imported')).toBeNull()
      expect(screen.queryAllByText('private case')).toHaveLength(
        action === 'edit' || action === 'replace XML' ? 1 : 0
      )
    }
  )
})
