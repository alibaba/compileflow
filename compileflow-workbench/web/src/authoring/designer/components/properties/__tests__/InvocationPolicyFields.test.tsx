import { fireEvent, screen } from '@testing-library/react'
import { expect, it, vi } from 'vitest'

import { renderWithAntd } from '@/test/renderWithAntd'

import { InvocationPolicyFields } from '../InvocationPolicyFields'

vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))

const warning = 'designer.props.common.broadRetryWarning'

it('advises about effective broad retry without changing the declared policy', () => {
  const onChange = vi.fn()
  const { rerender } = renderWithAntd(
    <InvocationPolicyFields value={{ maxAttempts: 3 }} onChange={onChange} />
  )
  expect(screen.getByText(warning)).toBeInTheDocument()
  rerender(
    <InvocationPolicyFields value={{ maxAttempts: 3, retryOn: 'always' }} onChange={onChange} />
  )
  expect(screen.getByText(warning)).toBeInTheDocument()
  rerender(
    <InvocationPolicyFields value={{ maxAttempts: 3, retryOn: 'transient' }} onChange={onChange} />
  )
  expect(screen.queryByText(warning)).not.toBeInTheDocument()
  rerender(
    <InvocationPolicyFields value={{ maxAttempts: 3, retryOn: 'never' }} onChange={onChange} />
  )
  expect(screen.queryByText(warning)).not.toBeInTheDocument()
  rerender(<InvocationPolicyFields value={{ maxAttempts: 1 }} onChange={onChange} />)
  expect(screen.queryByText(warning)).not.toBeInTheDocument()
  rerender(<InvocationPolicyFields onChange={onChange} />)
  expect(screen.queryByText(warning)).not.toBeInTheDocument()
  expect(onChange).not.toHaveBeenCalled()
})

it('keeps advanced settings collapsed for a basic policy and shows the real derived backoff default', () => {
  const onChange = vi.fn()
  renderWithAntd(<InvocationPolicyFields value={{ maxAttempts: 1 }} onChange={onChange} />)
  expect(
    screen.queryByRole('textbox', { name: 'designer.props.common.attemptTimeout' })
  ).not.toBeInTheDocument()
  fireEvent.click(screen.getByText('designer.props.common.invocationAdvanced'))
  expect(screen.getByPlaceholderText('designer.props.common.maxBackoffDefault')).toBeInTheDocument()
  expect(onChange).not.toHaveBeenCalled()
})
