import type { Graph } from '@antv/x6'
import { fireEvent, render, screen, waitFor } from '@testing-library/react'
import { App } from 'antd'
import { vi } from 'vitest'

import TbbpmNodePalette from '../TbbpmNodePalette'

// Wraps children in Ant Design's <App> so App.useApp() works in tests.
const renderWithApp = (ui: React.ReactElement) => render(<App>{ui}</App>)
const { dndDispose } = vi.hoisted(() => ({ dndDispose: vi.fn() }))

vi.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (key: string, params?: Record<string, string>) =>
      key === 'designer.palette.addNode' && params?.label ? `${key}:${params.label}` : key,
  }),
}))

vi.mock('@antv/x6', () => ({
  Graph: vi.fn(),
  Dnd: class {
    dispose = dndDispose
    start = vi.fn()
  },
}))

vi.mock('@/shared/styles/design-tokens', () => ({
  getNodeColor: vi.fn((_type: string) => `#color-${_type}`),
}))

describe('TbbpmNodePalette', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  describe('节点分类渲染', () => {
    it('should render all node categories', () => {
      renderWithApp(<TbbpmNodePalette graph={null} />)

      for (const category of [
        'flow',
        'task',
        'gateway',
        'subprocess',
        'loop',
        'control',
        'annotation',
      ]) {
        expect(screen.getByText(`designer.palette.tbbpm.cat.${category}`)).toBeInTheDocument()
      }
    })

    it('should render all node types', () => {
      renderWithApp(<TbbpmNodePalette graph={null} />)

      for (const category of ['subprocess', 'loop', 'control', 'annotation']) {
        fireEvent.click(screen.getByText(`designer.palette.tbbpm.cat.${category}`))
      }

      for (const type of [
        'start',
        'end',
        'autoTask',
        'waitTask',
        'timerTask',
        'scriptTask',
        'exclusive',
        'parallel',
        'inclusive',
        'subBpm',
        'bpmCall',
        'while',
        'foreach',
        'continue',
        'break',
        'note',
      ]) {
        expect(screen.getByText(`designer.palette.tbbpm.node.${type}`)).toBeInTheDocument()
      }
    })

    it('displays the total and accurate category node counts', () => {
      const { container } = renderWithApp(<TbbpmNodePalette graph={null} />)

      const counts = [...container.querySelectorAll('.palette-category-heading .palette-count')]
      expect(counts.map((count) => Number(count.textContent))).toEqual([2, 4, 3, 2, 2, 2, 1])
      expect(container.querySelector('.palette-library-heading .palette-count')).toHaveTextContent(
        '16'
      )
    })
  })

  describe('搜索功能', () => {
    it('should filter nodes based on search term', async () => {
      renderWithApp(<TbbpmNodePalette graph={null} />)

      const searchInput = screen.getByPlaceholderText('designer.palette.searchPlaceholder')

      fireEvent.change(searchInput, { target: { value: 'task' } })

      await waitFor(() => {
        expect(screen.getByText('designer.palette.tbbpm.node.autoTask')).toBeInTheDocument()
        expect(screen.getByText('designer.palette.tbbpm.node.waitTask')).toBeInTheDocument()
        expect(screen.getByText('designer.palette.tbbpm.node.scriptTask')).toBeInTheDocument()
        expect(
          screen.getByRole('button', {
            name: 'designer.palette.addNode:designer.palette.tbbpm.node.autoTask',
          })
        ).toBeInTheDocument()
      })
    })

    it('should show empty state when no results', async () => {
      renderWithApp(<TbbpmNodePalette graph={null} />)

      const searchInput = screen.getByPlaceholderText('designer.palette.searchPlaceholder')

      fireEvent.change(searchInput, { target: { value: 'nonexistent' } })

      await waitFor(() => {
        expect(screen.getByText('designer.palette.empty')).toBeInTheDocument()
      })
    })

    it('should clear search on input clear', async () => {
      renderWithApp(<TbbpmNodePalette graph={null} />)

      const searchInput = screen.getByPlaceholderText(
        'designer.palette.searchPlaceholder'
      ) as HTMLInputElement

      fireEvent.change(searchInput, { target: { value: 'task' } })
      await waitFor(() => expect(searchInput.value).toBe('task'))

      fireEvent.change(searchInput, { target: { value: '' } })
      await waitFor(() => {
        expect(screen.getByText('designer.palette.tbbpm.node.start')).toBeInTheDocument()
        expect(screen.getByText('designer.palette.tbbpm.node.exclusive')).toBeInTheDocument()
      })
    })
  })

  describe('折叠/展开功能', () => {
    it('should render collapse panels for categories', () => {
      renderWithApp(<TbbpmNodePalette graph={null} />)

      expect(screen.getByText('designer.palette.tbbpm.cat.flow')).toBeInTheDocument()
      expect(screen.getByText('designer.palette.tbbpm.cat.task')).toBeInTheDocument()
    })
  })

  describe('拖拽功能', () => {
    it('disposes the Dnd instance when the palette unmounts', () => {
      const mockGraph = { createNode: vi.fn().mockReturnValue({}) }
      const { unmount } = renderWithApp(<TbbpmNodePalette graph={mockGraph as unknown as Graph} />)

      unmount()

      expect(dndDispose).toHaveBeenCalledOnce()
    })
  })
})
