import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { beforeEach, expect, it, vi } from 'vitest'

import i18n, { i18nReady } from '@/shared/i18n'
import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'
import { renderWithAntd } from '@/test/renderWithAntd'

import CreateConnectionDialog from '../CreateConnectionDialog'

beforeEach(async () => {
  await i18nReady
  await i18n.changeLanguage('zh')
})

it('preserves the chosen target when autosave updates the process', async () => {
  const user = userEvent.setup()
  const process: UnifiedProcessDefinition = {
    type: 'TBBPM',
    id: 'flow',
    code: 'flow',
    name: 'Flow',
    nodes: ['source', 'first', 'chosen'].map((id) => ({
      id,
      name: id,
      type: 'autoTask',
      position: { x: 0, y: 0 },
      properties: {},
    })),
    connections: [],
  }
  const props = {
    open: true,
    initialNodeIds: ['source', 'first'],
    onCancel: vi.fn(),
    onCreate: vi.fn(),
  }
  const { rerender } = renderWithAntd(<CreateConnectionDialog {...props} process={process} />)
  await user.click((await screen.findAllByRole('combobox'))[1]!)
  await user.click(await screen.findByText('chosen · chosen'))
  expect(screen.getAllByRole('combobox')[1]!.closest('.ant-select')).toHaveTextContent(
    'chosen · chosen'
  )

  rerender(<CreateConnectionDialog {...props} process={{ ...process, updatedAt: Date.now() }} />)
  expect(screen.getAllByRole('combobox')[1]!.closest('.ant-select')).toHaveTextContent(
    'chosen · chosen'
  )

  await user.click(screen.getByRole('button', { name: /创\s*建/ }))
  await waitFor(() => expect(props.onCreate).toHaveBeenCalledExactlyOnceWith('source', 'chosen'))
})

it('reopens with the current selection after the previous dialog has closed', async () => {
  const process: UnifiedProcessDefinition = {
    type: 'TBBPM',
    id: 'flow',
    code: 'flow',
    name: 'Flow',
    nodes: ['source', 'first', 'chosen'].map((id) => ({
      id,
      name: id,
      type: 'autoTask',
      position: { x: 0, y: 0 },
      properties: {},
    })),
    connections: [],
  }
  const props = { process, onCancel: vi.fn(), onCreate: vi.fn() }
  const { rerender } = renderWithAntd(
    <CreateConnectionDialog {...props} open initialNodeIds={['source', 'first']} />
  )
  expect((await screen.findAllByRole('combobox'))[1]!.closest('.ant-select')).toHaveTextContent(
    'first · first'
  )

  rerender(<CreateConnectionDialog {...props} open={false} initialNodeIds={[]} />)
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
  rerender(<CreateConnectionDialog {...props} open initialNodeIds={['chosen', 'source']} />)

  await screen.findByRole('dialog')
  expect(screen.getAllByRole('combobox')[0]!.closest('.ant-select')).toHaveTextContent(
    'chosen · chosen'
  )
  expect(screen.getAllByRole('combobox')[1]!.closest('.ant-select')).toHaveTextContent(
    'source · source'
  )
})
