import { fireEvent, screen } from '@testing-library/react'
import { App } from 'antd'
import { expect, it, vi } from 'vitest'

import { renderWithAntd as render } from '@/test/renderWithAntd'

import DesignerHeader from '../DesignerHeader'

vi.mock('@/shared/hooks/useMediaQuery', () => ({ useMediaQuery: () => false }))
vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))

function openNameEditor() {
  const onNameDraftChange = vi.fn()
  const onUpdateName = vi.fn()
  render(
    <App>
      <DesignerHeader
        currentProcess={{
          type: 'TBBPM',
          id: 'flow',
          code: 'flow',
          name: 'Flow',
          nodes: [],
          connections: [],
        }}
        isModified={false}
        isSaving={false}
        canUndo={false}
        canRedo={false}
        onBack={vi.fn()}
        onSave={vi.fn()}
        onUndo={vi.fn()}
        onRedo={vi.fn()}
        onUpdateName={onUpdateName}
        onNameDraftChange={onNameDraftChange}
        showGridlines
      />
    </App>
  )
  fireEvent.click(screen.getByRole('button', { name: 'designer.header.editName' }))
  return {
    input: screen.getByRole('searchbox', { name: 'designer.header.editName' }),
    onNameDraftChange,
    onUpdateName,
  }
}

it('reports an uncommitted process name and clears it on explicit cancellation', () => {
  const { input, onNameDraftChange, onUpdateName } = openNameEditor()
  fireEvent.change(input, { target: { value: 'Renamed flow' } })
  expect(onNameDraftChange).toHaveBeenLastCalledWith(true)
  expect(onUpdateName).not.toHaveBeenCalled()
  fireEvent.keyDown(input, { key: 'Escape' })
  expect(onNameDraftChange).toHaveBeenLastCalledWith(false)
  expect(onUpdateName).not.toHaveBeenCalled()
})

it('does not report a name draft after returning to its saved value', () => {
  const { input, onNameDraftChange, onUpdateName } = openNameEditor()
  fireEvent.change(input, { target: { value: 'Renamed flow' } })
  fireEvent.change(input, { target: { value: 'Flow' } })
  expect(onNameDraftChange).toHaveBeenLastCalledWith(false)
  expect(onUpdateName).not.toHaveBeenCalled()
})

it('commits a pending name once on blur and releases its pending marker', () => {
  const { input, onNameDraftChange, onUpdateName } = openNameEditor()
  fireEvent.change(input, { target: { value: 'Renamed flow' } })
  fireEvent.blur(input)
  expect(onUpdateName).toHaveBeenCalledExactlyOnceWith('Renamed flow')
  expect(onNameDraftChange).toHaveBeenLastCalledWith(false)
})
