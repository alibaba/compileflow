import { fireEvent, render, screen } from '@testing-library/react'
import { App } from 'antd'
import { Provider } from 'react-redux'
import { beforeEach, describe, expect, it } from 'vitest'

import { useAppSelector } from '@/app/hooks'
import { store } from '@/app/store'
import i18n, { i18nReady } from '@/shared/i18n'
import { generateProcessXml } from '@/shared/processes/serialization/flowXml'
import { parseTbbpmXml } from '@/shared/processes/serialization/tbbpmXmlCodec'

import { db } from '../../api/processDatabase'
import { importData } from '../../api/processStorage'
import { DesignerProvider } from '../../context'
import { loadProcess, selectCurrentProcess } from '../../store/editorSlice'
import EdgePropertiesPanel from '../EdgePropertiesPanel'

const condition = 'amount > 200'

function CanonicalEdgePanel() {
  const process = useAppSelector(selectCurrentProcess)
  const edge = process?.connections.find((connection) => connection.sourceId === 'gateway')
  return <EdgePropertiesPanel edge={edge ?? null} />
}

describe('imported draft edge field ownership', () => {
  beforeEach(async () => {
    await i18nReady
    await i18n.changeLanguage('zh')
    await db.transaction('rw', db.processes, db.snapshots, db.templates, async () => {
      await db.processes.clear()
      await db.snapshots.clear()
      await db.templates.clear()
    })
  })

  it.each([1, 2])(
    'preserves the original condition when renaming a %s-outlet draft edge',
    async (outlets) => {
      const xml = `<bpm code="edgeDraft" name="Draft">
      <var name="amount" dataType="java.lang.Integer" inOutType="param"/>
      <start id="start"><transition to="gateway"/></start>
      <exclusive id="gateway">
        <transition name="Original" to="accepted" condition="amount &gt; 200"/>
        ${outlets === 2 ? '<transition to="rejected"/>' : ''}
      </exclusive>
      <end id="accepted"/>
      ${outlets === 2 ? '<end id="rejected"/>' : ''}
    </bpm>`
      const parsed = parseTbbpmXml(xml)
      expect(parsed.success, parsed.error?.message).toBe(true)
      expect(parsed.data?.connections.find((edge) => edge.sourceId === 'gateway')?.condition).toBe(
        condition
      )
      const original = parseTbbpmXml(generateProcessXml(parsed.data!))
      expect(
        original.data?.connections.find((edge) => edge.sourceId === 'gateway')?.condition
      ).toBe(condition)

      await expect(
        importData({
          formatVersion: 1,
          exportedAt: 1,
          workbenchVersion: 'test',
          processes: [
            {
              id: 'edge-draft',
              code: 'edgeDraft',
              name: 'Draft',
              type: 'TBBPM',
              definition: xml,
              createdAt: 1,
              updatedAt: 1,
            },
          ],
          snapshots: [],
          templates: [],
        })
      ).resolves.toEqual({ success: 1, skipped: 0, failed: 0 })
      await store.dispatch(loadProcess('edge-draft')).unwrap()
      render(
        <Provider store={store}>
          <App>
            <DesignerProvider>
              <CanonicalEdgePanel />
            </DesignerProvider>
          </App>
        </Provider>
      )

      const conditionInput = screen.queryByRole('textbox', { name: '条件表达式' })
      if (outlets === 1) expect(conditionInput).not.toBeInTheDocument()
      else expect(conditionInput).toHaveValue(condition)
      const nameInput = screen.getByRole('textbox', { name: '连线名称' })
      fireEvent.change(nameInput, { target: { value: 'Renamed' } })
      fireEvent.blur(nameInput)

      const current = selectCurrentProcess(store.getState())!
      const canonical = current.connections.find((edge) => edge.sourceId === 'gateway')
      const reopened = parseTbbpmXml(generateProcessXml(current))
      expect(reopened.success, reopened.error?.message).toBe(true)
      const serialized = reopened.data?.connections.find((edge) => edge.sourceId === 'gateway')
      expect({
        canonicalName: canonical?.name,
        canonicalCondition: canonical?.condition,
        reopenedName: serialized?.name,
        reopenedCondition: serialized?.condition,
      }).toEqual({
        canonicalName: 'Renamed',
        canonicalCondition: condition,
        reopenedName: 'Renamed',
        reopenedCondition: condition,
      })
    }
  )
})
