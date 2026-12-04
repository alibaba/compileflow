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
