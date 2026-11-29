import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { beforeEach, expect, it, vi } from 'vitest'

import i18n, { i18nReady } from '@/shared/i18n'
import { renderWithAntd } from '@/test/renderWithAntd'

import type { UnifiedProcessDefinition } from '../../types/flowDefinition'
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
    initialNodeIds: ['source', 'first'],
    onCancel: vi.fn(),
    onCreate: vi.fn(),
  }
  const { rerender } = renderWithAntd(<CreateConnectionDialog {...props} process={process} />)
  await user.click(screen.getAllByRole('combobox')[1]!)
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
