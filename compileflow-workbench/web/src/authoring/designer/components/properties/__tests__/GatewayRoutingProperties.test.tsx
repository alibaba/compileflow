import { fireEvent, render, screen } from '@testing-library/react'
import { Provider } from 'react-redux'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { store } from '@/app/store'
import i18n, { i18nReady } from '@/shared/i18n'

import { loadOperateProcess } from '../../../store/editorSlice'
import { GatewayRoutingProperties } from '../GatewayRoutingProperties'

function panel(defaultConnectionId: unknown, onChange = vi.fn()) {
  return (
    <Provider store={store}>
      <GatewayRoutingProperties
        nodeId="join"
        defaultConnectionId={defaultConnectionId as string | undefined}
        onDefaultConnectionChange={onChange}
      />
    </Provider>
  )
}

describe('imported join gateway defaults', () => {
  beforeEach(async () => {
    await i18nReady
    await i18n.changeLanguage('en')
    store.dispatch(loadOperateProcess.pending('join-document', 'flow'))
    store.dispatch(
      loadOperateProcess.fulfilled(
        {
          flow: {
            type: 'BPMN',
            id: 'flow',
            code: 'flow',
            name: 'Flow',
            nodes: [
              {
                id: 'join',
                type: 'bpmn:ExclusiveGateway',
                position: { x: 0, y: 0 },
                properties: {},
              },
              { id: 'end', type: 'bpmn:EndEvent', position: { x: 200, y: 0 }, properties: {} },
            ],
            connections: [
              { id: 'leftIn', sourceId: 'left', targetId: 'join' },
              { id: 'rightIn', sourceId: 'right', targetId: 'join' },
              { id: 'leave', sourceId: 'join', targetId: 'end' },
            ],
          },
          warnings: [],
          operateProcessCode: 'flow',
          revision: '00000000-0000-4000-8000-000000000001',
        },
        'join-document',
        'flow'
      )
    )
  })

  it('preserves a legal declaration and allows clearing an unresolved imported reference', () => {
    const onChange = vi.fn()
    const view = render(panel('leave', onChange))
    expect(screen.getByRole('combobox', { name: 'Default outgoing flow' })).toBeInTheDocument()
    expect(screen.getByText('leave -> end')).toBeInTheDocument()
    expect(onChange).not.toHaveBeenCalled()

    view.rerender(panel('missing', onChange))
    expect(screen.getByText('missing')).toBeInTheDocument()
    fireEvent.click(view.container.querySelector('.ant-select-clear')!)
    expect(onChange).toHaveBeenCalledTimes(1)
    expect(onChange.mock.calls[0][0]).toBeUndefined()

    view.rerender(panel(undefined, onChange))
    expect(
      screen.queryByRole('combobox', { name: 'Default outgoing flow' })
    ).not.toBeInTheDocument()
    expect(
      screen.getByText(i18n.t('designer.props.common.gatewayJoinNoConfig'))
    ).toBeInTheDocument()
  })

  it('shows malformed clipboard data as a repairable field without rendering it as a select value', () => {
    const onChange = vi.fn()
    render(panel({ id: 'missing' }, onChange))
    expect(
      screen.getByText(i18n.t('designer.props.common.propertyValueInvalidShape'))
    ).toHaveAttribute('role', 'alert')
    expect(onChange).not.toHaveBeenCalled()
    fireEvent.click(
      screen.getByRole('button', {
        name: i18n.t('designer.props.common.removeInvalidPropertyValue'),
      })
    )
    expect(onChange).toHaveBeenCalledWith(undefined)
  })
})
