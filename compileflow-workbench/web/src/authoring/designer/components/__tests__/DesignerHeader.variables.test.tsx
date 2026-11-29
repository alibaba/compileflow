import { fireEvent, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { App } from 'antd'
import { it, expect, vi } from 'vitest'

import DesignerHeader from '../DesignerHeader'
const view = vi.hoisted(() => ({ compact: false }))
vi.mock('@/shared/hooks/useMediaQuery', () => ({ useMediaQuery: () => view.compact }))
vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))
it.each([
  { compact: false, type: 'BPMN', visible: true },
  { compact: true, type: 'BPMN', visible: true },
  { compact: true, type: 'TBBPM', visible: true },
] as const)(
  'allows editing variables type=$type compact=$compact',
  async ({ compact, type, visible }) => {
    view.compact = compact
    const props = {
      currentProcess: {
        type,
        id: 'flow',
        code: 'flow',
        name: 'Flow',
        nodes: [],
        connections: [],
        variables: [],
      },
      isModified: false,
      isSaving: false,
      canUndo: false,
      canRedo: false,
      onBack: vi.fn(),
      onSave: vi.fn(),
      onUndo: vi.fn(),
      onRedo: vi.fn(),
      onUpdateName: vi.fn(),
      showGridlines: true,
      onShowVariables: vi.fn(),
    }
    render(
      <App>
        <DesignerHeader {...props} />
      </App>
    )
    if (compact) {
      await userEvent.click(
        screen.getByRole('button', { name: 'designer.header.menu.moreActions' })
      )
      await screen.findByRole('menu')
      await userEvent.hover(
        screen.getByRole('menuitem', { name: /designer.header.menu.toolsGroup/ })
      )
      await screen.findByRole('menuitem', { name: /designer.header.validate/ })
      expect(screen.queryByRole('menuitem', { name: /designer.header.variables/ }) !== null).toBe(
        visible
      )
      fireEvent.click(screen.getByRole('menuitem', { name: /designer.header.variables/ }))
      expect(props.onShowVariables).toHaveBeenCalledOnce()
    } else {
      fireEvent.click(screen.getByRole('button', { name: 'designer.header.variables' }))
      expect(props.onShowVariables).toHaveBeenCalledOnce()
    }
  }
)
