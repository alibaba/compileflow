import { act, cleanup, fireEvent, render, screen } from '@testing-library/react'
import { App, ConfigProvider } from 'antd'
import { Provider } from 'react-redux'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { store, UndoActionCreators } from '@/app/store'
import { loadOperateProcess } from '@/authoring/designer/store/editorSlice'
import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'

import { useDesignerPageActions } from '../useDesignerPageActions'

vi.mock('@/authoring/designer/canvas/canvasExport', () => ({ exportBoth: vi.fn() }))

const flow: UnifiedProcessDefinition = {
  id: 'export-feedback',
  code: 'export-feedback',
  name: 'Export feedback',
  type: 'TBBPM',
  nodes: [],
  connections: [],
}

function ExportButton() {
  const { actions } = useDesignerPageActions({
    currentProcess: flow,
    xmlForExport: '<bpm code="export-feedback" />',
    beginXmlReplacement: () => (apply) => {
      apply()
      return true
    },
    graph: null,
    dispatch: store.dispatch,
    navigate: vi.fn(),
    copyNodes: vi.fn(),
    pasteNodes: vi.fn(),
    selectedNodeId: null,
  })
  return <button onClick={actions.onExportXml}>Export definition</button>
}

function OtherFeedback() {
  const { message } = App.useApp()
  return (
    <button onClick={() => void message.info({ content: 'Unrelated feedback', duration: 0 })}>
      Show unrelated feedback
    </button>
  )
}

function Harness({ showExport = true }: { showExport?: boolean }) {
  return (
    <Provider store={store}>
      <ConfigProvider theme={{ token: { motion: false } }}>
        <App>
          {showExport && <ExportButton />}
          <OtherFeedback />
        </App>
      </ConfigProvider>
    </Provider>
  )
}

function exportNotices() {
  return Array.from(document.querySelectorAll('.ant-message-notice')).filter((notice) =>
    notice.textContent?.includes('XML 已导出')
  )
}

async function advance(milliseconds: number) {
  await act(async () => {
    await vi.advanceTimersByTimeAsync(milliseconds)
  })
}

async function exportXml() {
  await act(async () => {
    fireEvent.click(screen.getByRole('button', { name: 'Export definition' }))
  })
  await advance(32)
}

describe('designer XML export feedback lifetime', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: [
        'Date',
        'setTimeout',
        'clearTimeout',
        'setInterval',
        'clearInterval',
        'requestAnimationFrame',
        'cancelAnimationFrame',
      ],
    })
    vi.stubGlobal(
      'URL',
      class extends URL {
        static createObjectURL() {
          return 'blob:export-feedback'
        }

        static revokeObjectURL() {}
      }
    )
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})
    store.dispatch(loadOperateProcess.pending('export-feedback-request', flow.code))
    store.dispatch(
      loadOperateProcess.fulfilled(
        { flow, operateProcessCode: flow.code, revision: 'revision-1', warnings: [] },
        'export-feedback-request',
        flow.code
      )
    )
    store.dispatch(UndoActionCreators.clearHistory())
  })

  afterEach(() => {
    cleanup()
    vi.clearAllTimers()
    vi.useRealTimers()
    vi.restoreAllMocks()
    vi.unstubAllGlobals()
  })

  it('shows a real Ant Design notice and dismisses it after its normal lifetime', async () => {
    render(<Harness />)
    await exportXml()
    expect(exportNotices()).toHaveLength(1)

    await advance(2600)
    expect(exportNotices()).toHaveLength(1)
    await advance(1000)
    expect(exportNotices()).toHaveLength(0)
  })

  it('gives a repeated export a fresh lifetime beyond the previous notice deadline', async () => {
    render(<Harness />)
    await exportXml()
    await advance(2500)
    await exportXml()

    // The first notice has expired; the second export still needs its own feedback.
    await advance(600)
    expect(exportNotices()).toHaveLength(1)
    await advance(2000)
    expect(exportNotices()).toHaveLength(1)
    await advance(1000)
    expect(exportNotices()).toHaveLength(0)
  })

  it('removes only its own feedback when the exporting hook unmounts', async () => {
    const view = render(<Harness />)
    await exportXml()
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'Show unrelated feedback' }))
    })
    await advance(32)
    expect(exportNotices()).toHaveLength(1)
    expect(screen.getByText('Unrelated feedback')).toBeVisible()

    view.rerender(<Harness showExport={false} />)
    await advance(400)
    expect(exportNotices()).toHaveLength(0)
    expect(screen.getByText('Unrelated feedback')).toBeVisible()

    view.rerender(<Harness />)
    await exportXml()
    expect(exportNotices()).toHaveLength(1)
    expect(screen.getByText('Unrelated feedback')).toBeVisible()
  })
})
