import { fireEvent, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { App } from 'antd'
import { expect, test, vi } from 'vitest'

import ConditionExpressionEditor from '@/authoring/designer/components/ConditionExpressionEditor'
import { ExpressionBuilder } from '@/authoring/designer/components/ExpressionBuilder'
import i18n, { i18nReady } from '@/shared/i18n'

test('visual insertion permits the same variable on both sides of a comparison', async () => {
  await i18nReady
  await i18n.changeLanguage('en')
  const onChange = vi.fn()
  render(
    <App>
      <ExpressionBuilder
        variables={[{ name: 'amount', type: 'java.lang.Integer' }]}
        onChange={onChange}
      />
    </App>
  )
  const user = userEvent.setup()
  await user.click(screen.getByText(i18n.t('designer.expr.modeVisual')))
  const chooseAmount = async () => {
    await user.click(screen.getByRole('combobox'))
    await user.click(
      await screen.findByText('amount', { selector: '.ant-select-item-option-content span' })
    )
  }
  await chooseAmount()
  const input = screen.getByRole('textbox') as HTMLTextAreaElement
  expect(input).toHaveValue('amount')
  fireEvent.change(input, { target: { value: 'amount == ' } })
  input.setSelectionRange(10, 10)

  await chooseAmount()

  expect(input).toHaveValue('amount == amount')
  expect(onChange).toHaveBeenLastCalledWith('amount == amount')
})

test('String equality template emits null-safe Java value comparison', async () => {
  await i18nReady
  await i18n.changeLanguage('en')
  const onChange = vi.fn()
  render(
    <App>
      <ExpressionBuilder onChange={onChange} />
    </App>
  )
  fireEvent.click(screen.getByText(i18n.t('designer.expr.panelTemplates')))
  const title = screen.getByText('String equality')
  const row = title.closest('.expression-builder-template-item')!
  fireEvent.click(row.querySelector('button')!)
  expect(onChange).toHaveBeenLastCalledWith('"value".equals(variable)')
})

test('valid Java guard containing a brace string can be confirmed', async () => {
  await i18nReady
  await i18n.changeLanguage('en')
  const onOk = vi.fn()
  render(
    <App>
      <ConditionExpressionEditor
        visible
        type="TBBPM"
        condition={'variable.startsWith("{")'}
        onOk={onOk}
        onCancel={() => {}}
      />
    </App>
  )
  fireEvent.click(screen.getByRole('button', { name: i18n.t('common.confirm') }))
  expect(onOk).toHaveBeenCalledWith('variable.startsWith("{")')
})

test('the expression builder accepts Java literals, arrays and multi-argument methods', async () => {
  await i18n.changeLanguage('en')
  render(
    <App>
      <ExpressionBuilder value={'java.util.Objects.equals(values[0], "{中文}")'} />
    </App>
  )
  expect(screen.getByText(i18n.t('designer.expr.validation.ok'))).toBeInTheDocument()
  fireEvent.click(screen.getByText(i18n.t('designer.expr.panelFunctions')))
  expect(screen.getByText('Integer.parseInt(str)')).toBeInTheDocument()
  expect(screen.getByText('str == null ? 0 : str.length()')).toBeInTheDocument()
  expect(screen.queryByText('isEmpty(str)')).not.toBeInTheDocument()
})

test.each(['${ready}', '#{ready}'])(
  'an invalid condition draft %s remains editable and cannot be confirmed',
  async (condition) => {
    await i18nReady
    await i18n.changeLanguage('en')
    const onOk = vi.fn()
    render(
      <App>
        <ConditionExpressionEditor
          visible
          type="TBBPM"
          condition={condition}
          onOk={onOk}
          onCancel={() => {}}
        />
      </App>
    )
    const input = screen.getByRole('textbox', { name: i18n.t('designer.condition.content') })
    expect(input).toHaveValue(condition)
    fireEvent.click(screen.getByRole('button', { name: i18n.t('common.confirm') }))
    expect(onOk).not.toHaveBeenCalled()
    fireEvent.change(input, { target: { value: 'ready' } })
    fireEvent.click(screen.getByRole('button', { name: i18n.t('common.confirm') }))
    expect(onOk).toHaveBeenCalledExactlyOnceWith('ready')
  }
)

test('keeps the corrected expression exactly as entered after an invalid draft', async () => {
  await i18nReady
  await i18n.changeLanguage('en')
  const onOk = vi.fn()
  const editor = (condition: string) => (
    <App>
      <ConditionExpressionEditor
        visible
        type="BPMN"
        condition={condition}
        onOk={onOk}
        onCancel={() => {}}
      />
    </App>
  )
  const { rerender } = render(editor('ready'))
  rerender(editor('${ready}'))
  const input = screen.getByRole('textbox', { name: i18n.t('designer.condition.content') })
  expect(input).toHaveValue('${ready}')
  fireEvent.click(screen.getByRole('button', { name: i18n.t('common.confirm') }))
  expect(onOk).not.toHaveBeenCalled()
  fireEvent.change(input, { target: { value: '  ready  ' } })
  fireEvent.click(screen.getByRole('button', { name: i18n.t('common.confirm') }))
  expect(onOk).toHaveBeenCalledExactlyOnceWith('  ready  ')
})
