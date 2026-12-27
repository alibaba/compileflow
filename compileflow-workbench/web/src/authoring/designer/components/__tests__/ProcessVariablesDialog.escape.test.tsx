import { fireEvent, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { Provider } from 'react-redux'
import { expect, it, vi } from 'vitest'

import { store } from '@/app/store'
import { renderWithAntd } from '@/test/renderWithAntd'

import { loadOperateProcess } from '../../store/editorSlice'
import ProcessVariablesDialog from '../ProcessVariablesDialog'

vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))

it('dismisses the direction list before the variable editor and preserves its unsaved values', async () => {
  const request = 'variable-escape-boundary'
  store.dispatch(loadOperateProcess.pending(request, 'flow'))
  store.dispatch(
    loadOperateProcess.fulfilled(
      {
        flow: {
          id: 'flow',
          code: 'flow',
          name: 'Flow',
          type: 'TBBPM',
          nodes: [],
          connections: [],
          variables: [],
        },
        operateProcessCode: 'flow',
        revision: '00000000-0000-4000-8000-000000000001',
        warnings: [],
      },
      request,
      'flow'
    )
  )
  const onClose = vi.fn()
  renderWithAntd(
    <Provider store={store}>
      <ProcessVariablesDialog open onClose={onClose} />
    </Provider>
  )
  const user = userEvent.setup()
  await user.click(screen.getByRole('button', { name: /designer\.variableManager\.add/ }))
  const name = screen.getByRole('textbox', { name: 'designer.variableManager.field.name' })
  await user.type(name, 'unsavedDirectionDraft')
  const direction = screen.getByRole('combobox', {
    name: 'designer.variableManager.field.direction',
  })
  expect(screen.getByText('designer.variableManager.roleHelp.param')).toBeVisible()
  for (const value of ['inner', 'return']) {
    await user.click(direction)
    await user.click(
      screen.getByText(`designer.variableManager.dir.${value} (${value})`, {
        selector: '.ant-select-item-option-content',
      })
    )
    expect(screen.getByText(`designer.variableManager.roleHelp.${value}`)).toBeVisible()
    expect(screen.queryByText('designer.variableManager.roleHelp.param')).not.toBeInTheDocument()
  }
  await user.click(direction)
  expect(direction).toHaveAttribute('aria-expanded', 'true')

  fireEvent.keyDown(direction, { key: 'Escape', code: 'Escape', keyCode: 27, which: 27 })
  await waitFor(() => expect(direction).toHaveAttribute('aria-expanded', 'false'))
  expect(name).toHaveValue('unsavedDirectionDraft')
  expect(name).toBeInTheDocument()
  expect(screen.getAllByRole('dialog')).toHaveLength(2)
  expect(onClose).not.toHaveBeenCalled()

  fireEvent.keyDown(name, { key: 'Escape', code: 'Escape', keyCode: 27, which: 27 })
  await waitFor(() => expect(name).not.toBeInTheDocument())
  expect(screen.getAllByRole('dialog')).toHaveLength(1)
  expect(onClose).not.toHaveBeenCalled()

  fireEvent.keyDown(window, { key: 'Escape' })
  expect(onClose).toHaveBeenCalledOnce()
  expect(store.getState().editor.present.currentProcess?.variables).toEqual([])
})
