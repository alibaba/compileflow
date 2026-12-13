import { act, fireEvent, screen, waitFor } from '@testing-library/react'
import { App } from 'antd'
import { Provider } from 'react-redux'
import { ActionCreators as UndoActionCreators } from 'redux-undo'
import { describe, expect, it, vi } from 'vitest'

import { store } from '@/app/store'
import { renderWithAntd as render } from '@/test/renderWithAntd'

import { loadOperateProcess, updateProcessInfo } from '../../store/editorSlice'
import ProcessVariablesDialog from '../ProcessVariablesDialog'

vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))

function load(request: string, name: string) {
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
          variables: [{ name, type: 'java.lang.String', inOutType: 'param' }],
        },
        operateProcessCode: 'flow',
        revision: '00000000-0000-4000-8000-000000000001',
        warnings: [],
      },
      request,
      'flow'
    )
  )
}

describe('variable form document ownership', () => {
  it.each(['before-save', 'during-validation'] as const)(
    'does not save old values after reload %s',
    async (when) => {
      load('old', 'oldValue')
      render(
        <Provider store={store}>
          <ProcessVariablesDialog open onClose={vi.fn()} />
        </Provider>
      )
      fireEvent.click(screen.getByRole('button', { name: 'common.edit' }))
      fireEvent.change(screen.getByLabelText('designer.variableManager.field.name'), {
        target: { value: 'obsoleteValue' },
      })
      if (when === 'before-save') act(() => load('new', 'newValue'))
      const save = screen.queryByRole('button', { name: 'common.save' })
      if (save) fireEvent.click(save)
      if (when === 'during-validation') act(() => load('new', 'newValue'))
      await waitFor(() =>
        expect(screen.queryByRole('button', { name: 'common.save' })).not.toBeInTheDocument()
      )
      expect(
        store.getState().editor.present.currentProcess?.variables?.map((variable) => variable.name)
      ).toEqual(['newValue'])
    }
  )
})

describe('variable form history ownership', () => {
  it('does not overwrite another variable after undo changes the variable rows in the same document', async () => {
    load('history-owner', 'original')
    const originalVariables = store.getState().editor.present.currentProcess!.variables!
    store.dispatch(UndoActionCreators.clearHistory())
    store.dispatch(
      updateProcessInfo({
        variables: [
          { name: 'added', type: 'java.lang.String', inOutType: 'param' },
          ...originalVariables,
        ],
      })
    )
    const documentId = store.getState().editor.present.documentRequestId
    render(
      <Provider store={store}>
        <ProcessVariablesDialog open onClose={vi.fn()} />
      </Provider>
    )
    fireEvent.click(screen.getAllByRole('button', { name: 'common.edit' })[0])
    fireEvent.change(screen.getByLabelText('designer.variableManager.field.name'), {
      target: { value: 'obsoleteAdded' },
    })

    act(() => {
      store.dispatch(UndoActionCreators.undo())
    })
    expect(store.getState().editor.present.documentRequestId).toBe(documentId)
    const save = screen.queryByRole('button', { name: 'common.save' })
    if (save) fireEvent.click(save)
    await waitFor(() =>
      expect(screen.queryByRole('button', { name: 'common.save' })).not.toBeInTheDocument()
    )
    expect(store.getState().editor.present.currentProcess?.variables).toEqual(originalVariables)
  })

  it('retains an edit when unrelated process metadata changes', async () => {
    load('metadata-owner', 'currentValue')
    render(
      <Provider store={store}>
        <ProcessVariablesDialog open onClose={vi.fn()} />
      </Provider>
    )
    fireEvent.click(screen.getByRole('button', { name: 'common.edit' }))
    fireEvent.change(screen.getByLabelText('designer.variableManager.field.name'), {
      target: { value: 'renamedValue' },
    })
    act(() => {
      store.dispatch(updateProcessInfo({ name: 'Renamed process' }))
    })

    fireEvent.click(screen.getByRole('button', { name: 'common.save' }))
    await waitFor(() =>
      expect(screen.queryByRole('button', { name: 'common.save' })).not.toBeInTheDocument()
    )
    expect(store.getState().editor.present.currentProcess?.variables).toEqual([
      { name: 'renamedValue', type: 'java.lang.String', inOutType: 'param' },
    ])
    expect(store.getState().editor.present.currentProcess?.name).toBe('Renamed process')
  })
})

describe('variable deletion ownership', () => {
  it.each(['document', 'variables'] as const)(
    'does not confirm deletion against replacement %s',
    async (replacement) => {
      load('delete-original', 'original')
      render(
        <Provider store={store}>
          <App>
            <ProcessVariablesDialog open onClose={vi.fn()} />
          </App>
        </Provider>
      )
      fireEvent.click(screen.getByRole('button', { name: 'common.delete' }))
      expect(await screen.findByRole('button', { name: 'OK' })).toBeInTheDocument()

      await act(async () => {
        if (replacement === 'document') load('delete-replacement', 'replacement')
        else {
          store.dispatch(
            updateProcessInfo({
              variables: [{ name: 'replacement', type: 'java.lang.String', inOutType: 'param' }],
            })
          )
        }
      })
      const staleConfirmation = screen.queryByRole('button', { name: 'OK' })
      if (staleConfirmation) fireEvent.click(staleConfirmation)

      await waitFor(() =>
        expect(store.getState().editor.present.currentProcess?.variables).toEqual([
          { name: 'replacement', type: 'java.lang.String', inOutType: 'param' },
        ])
      )
      expect(screen.queryByRole('button', { name: 'OK' })).not.toBeInTheDocument()
    }
  )

  it('deletes the explicitly confirmed variable while retaining unrelated metadata changes', async () => {
    load('delete-current', 'current')
    render(
      <Provider store={store}>
        <App>
          <ProcessVariablesDialog open onClose={vi.fn()} />
        </App>
      </Provider>
    )
    fireEvent.click(screen.getByRole('button', { name: 'common.delete' }))
    expect(await screen.findByRole('button', { name: 'OK' })).toBeInTheDocument()
    await act(async () => {
      store.dispatch(updateProcessInfo({ name: 'Renamed process' }))
    })
    fireEvent.click(screen.getByRole('button', { name: 'OK' }))
    await waitFor(() =>
      expect(store.getState().editor.present.currentProcess?.variables).toEqual([])
    )
    expect(store.getState().editor.present.currentProcess?.name).toBe('Renamed process')
  })
})

describe('variable form required values', () => {
  it.each(['name', 'type'] as const)(
    'rejects a whitespace-only %s before changing the document',
    async (field) => {
      load(`whitespace-${field}`, 'currentValue')
      render(
        <Provider store={store}>
          <ProcessVariablesDialog open onClose={vi.fn()} />
        </Provider>
      )
      fireEvent.click(screen.getByRole('button', { name: 'common.edit' }))
      const label =
        field === 'name'
          ? 'designer.variableManager.field.name'
          : 'designer.variableManager.field.dataType'
      const requiredMessage =
        field === 'name'
          ? 'designer.variableManager.field.nameRequired'
          : 'designer.variableManager.field.dataTypeRequired'
      fireEvent.change(screen.getByLabelText(label), { target: { value: ' \t ' } })
      fireEvent.click(screen.getByRole('button', { name: 'common.save' }))

      expect(await screen.findByText(requiredMessage)).toBeInTheDocument()
      expect(store.getState().editor.present.currentProcess?.variables).toEqual([
        { name: 'currentValue', type: 'java.lang.String', inOutType: 'param' },
      ])

      const validValue = field === 'name' ? 'orderId' : 'java.lang.Integer'
      fireEvent.change(screen.getByLabelText(label), {
        target: { value: `  ${validValue}  ` },
      })
      fireEvent.click(screen.getByRole('button', { name: 'common.save' }))
      await waitFor(() =>
        expect(store.getState().editor.present.currentProcess?.variables).toEqual([
          {
            name: 'currentValue',
            type: 'java.lang.String',
            inOutType: 'param',
            [field]: validValue,
          },
        ])
      )
      expect(screen.queryByRole('button', { name: 'common.save' })).not.toBeInTheDocument()
    }
  )
})
