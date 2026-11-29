import { fireEvent, screen } from '@testing-library/react'
import { expect, it, vi } from 'vitest'

import i18n, { i18nReady } from '@/shared/i18n'
import { renderWithAntd } from '@/test/renderWithAntd'

import { ReconcileActionEditor } from '../ActionEditor'

vi.mock('../ScriptSourceEditor', () => ({ ScriptSourceEditor: () => null }))

it('lets the author choose a deployed reconcile script executor and explains the built-in Java restriction', async () => {
  await i18nReady
  await i18n.changeLanguage('en')
  const onChange = vi.fn()
  const view = renderWithAntd(
    <ReconcileActionEditor value={{ actionType: 'class' }} onChange={onChange} />
  )
  fireEvent.mouseDown(screen.getByRole('combobox'))
  fireEvent.click(await screen.findByText(i18n.t('designer.props.common.actionTypeScript')))
  expect(onChange).toHaveBeenCalledWith(
    expect.objectContaining({ actionType: 'script', language: undefined })
  )

  for (const language of [undefined, 'java', 'custom']) {
    view.rerender(
      <ReconcileActionEditor value={{ actionType: 'script', language }} onChange={onChange} />
    )
    if (language === 'custom') {
      expect(screen.queryByRole('note')).not.toBeInTheDocument()
    } else {
      expect(screen.getByRole('note')).toHaveTextContent('EffectReconcileOutcome')
    }
  }
})
