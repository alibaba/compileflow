import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { App } from 'antd'
import { expect, test, vi } from 'vitest'

import i18n, { i18nReady } from '@/shared/i18n'

import ConditionExpressionEditor from '../ConditionExpressionEditor'

test.each(['{Enter}', ' '])(
  'inserts variables and operators with keyboard activation %j',
  async (activation) => {
    await i18nReady
    await i18n.changeLanguage('en')
    const onOk = vi.fn()
    render(
      <App>
        <ConditionExpressionEditor
          visible
          type="TBBPM"
          variables={[{ name: 'amount', type: 'java.lang.Integer' }]}
          onOk={onOk}
          onCancel={() => {}}
        />
      </App>
    )
    const user = userEvent.setup()
    const input = screen.getByRole('textbox', { name: i18n.t('designer.condition.content') })
    await user.click(input)

    await user.tab()
    expect(screen.getByRole('button', { name: 'amount' })).toHaveFocus()
    await user.keyboard(activation)
    expect(input).toHaveValue('amount')
    await waitFor(() => expect(input).toHaveFocus())

    await user.tab()
    await user.tab()
    expect(screen.getByRole('button', { name: '==' })).toHaveFocus()
    await user.keyboard(activation)
    expect(input).toHaveValue('amount == ')
    await waitFor(() => expect(input).toHaveFocus())

    await user.tab()
    expect(screen.getByRole('button', { name: 'amount' })).toHaveFocus()
    await user.keyboard(activation)
    expect(input).toHaveValue('amount == amount')
    await user.click(screen.getByRole('button', { name: i18n.t('common.confirm') }))
    expect(onOk).toHaveBeenCalledExactlyOnceWith('amount == amount')
  }
)

test('inserts at the visible caret after CRLF and retains the original condition whitespace', async () => {
  await i18nReady
  await i18n.changeLanguage('en')
  const onOk = vi.fn()
  const prefix = '  ready &&\r\n'
  render(
    <App>
      <ConditionExpressionEditor
        visible
        type="BPMN"
        condition={prefix + 'value > 0 '}
        variables={[{ name: 'amount', type: 'java.lang.Integer' }]}
        onOk={onOk}
        onCancel={() => {}}
      />
    </App>
  )
  const user = userEvent.setup()
  const input = screen.getByRole<HTMLTextAreaElement>('textbox', {
    name: i18n.t('designer.condition.content'),
  })
  await user.click(input)
  const start = input.value.indexOf('value')
  input.setSelectionRange(start, start + 'value'.length)
  await user.click(screen.getByRole('button', { name: 'amount' }))
  expect(input).toHaveValue('  ready &&\namount > 0 ')
  await waitFor(() => expect(input).toHaveFocus())
  await user.keyboard('{End} ')
  await user.click(screen.getByRole('button', { name: i18n.t('common.confirm') }))
  expect(onOk).toHaveBeenCalledExactlyOnceWith(prefix + 'amount > 0  ')
})
