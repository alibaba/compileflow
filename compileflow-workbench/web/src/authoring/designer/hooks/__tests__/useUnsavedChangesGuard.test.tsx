import { act, fireEvent, screen, waitFor } from '@testing-library/react'
import { createMemoryRouter, RouterProvider } from 'react-router-dom'
import { expect, it, vi } from 'vitest'

import i18n from '@/shared/i18n'
import { renderWithAntd as render } from '@/test/renderWithAntd'

import { useUnsavedChangesGuard } from '../useUnsavedChangesGuard'

async function startSave() {
  await i18n.changeLanguage('en')
  let resolveSave!: (saved: boolean) => void
  const pendingSave = new Promise<boolean>((resolve) => {
    resolveSave = resolve
  })
  const save = vi.fn(() => pendingSave)

  function Editor() {
    const { dialog } = useUnsavedChangesGuard(true, save)
    return <>{dialog}</>
  }

  const router = createMemoryRouter(
    [
      { path: '/a', element: <Editor /> },
      { path: '/b', element: <p>Page B</p> },
      { path: '/c', element: <p>Page C</p> },
    ],
    { initialEntries: ['/a'] }
  )
  render(<RouterProvider router={router} />)
  await act(async () => {
    await router.navigate('/b')
  })
  const saveButton = await screen.findByRole('button', {
    name: i18n.t('designer.actions.saveAndLeave'),
  })
  await waitFor(() => expect(saveButton).toBeEnabled())
  fireEvent.click(saveButton)
  await waitFor(() => expect(save).toHaveBeenCalledTimes(1))

  async function finish(saved: boolean) {
    await act(async () => {
      resolveSave(saved)
      await pendingSave
    })
  }

  return { router, finish }
}

it('allows the exact confirmed navigation after saving', async () => {
  const { router, finish } = await startSave()
  await finish(true)
  await waitFor(() => expect(router.state.location.pathname).toBe('/b'))
})

it('does not authorize a replacement navigation with the previous save confirmation', async () => {
  const { router, finish } = await startSave()
  await act(async () => {
    await router.navigate('/c')
  })
  expect(router.state.location.pathname).toBe('/a')
  expect([...router.state.blockers.values()][0]?.location?.pathname).toBe('/c')

  await finish(true)
  expect(router.state.location.pathname).toBe('/a')
  const discard = await screen.findByRole('button', {
    name: i18n.t('designer.actions.leaveWithoutSaving'),
  })
  await waitFor(() => expect(discard).toBeEnabled())
  fireEvent.click(discard)
  await waitFor(() => expect(router.state.location.pathname).toBe('/c'))
})

it('keeps the pending navigation blocked if saving fails', async () => {
  const { router, finish } = await startSave()
  await finish(false)
  expect(router.state.location.pathname).toBe('/a')
  expect([...router.state.blockers.values()][0]?.state).toBe('blocked')
})
