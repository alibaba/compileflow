import { fireEvent, screen } from '@testing-library/react'
import { expect, it, vi } from 'vitest'

import { renderWithAntd } from '@/test/renderWithAntd'

import { ProcessCallTargetFields } from '../ProcessCallTargetFields'

vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))

it('requires explicit repair of conflicting exact references without losing the selected value', () => {
  const onChange = vi.fn()
  renderWithAntd(
    <ProcessCallTargetFields
      value={{ classpath: 'flows/child.bpm', version: 'v1' }}
      onChange={onChange}
    />
  )
  expect(screen.getAllByText('designer.props.common.chooseOneSource').length).toBeGreaterThan(0)
  expect(onChange).not.toHaveBeenCalled()
  fireEvent.mouseDown(
    screen.getByRole('combobox', { name: 'designer.props.processCall.targetType' })
  )
  fireEvent.click(
    screen.getByText('designer.props.processCall.targetType.version', {
      selector: '.ant-select-item-option-content',
    })
  )
  expect(onChange).toHaveBeenLastCalledWith({ classpath: undefined, version: 'v1' })
})
