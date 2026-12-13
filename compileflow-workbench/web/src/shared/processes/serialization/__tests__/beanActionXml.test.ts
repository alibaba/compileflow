import { describe, expect, test } from 'vitest'

import {
  BPMN_ACTION_XML,
  type ActionXmlDialect,
  generateActionElementXml,
  parseActionElement,
} from '../actionXml'

const DIALECTS: Array<{ name: string; dialect: ActionXmlDialect }> = [
  { name: 'TBBPM', dialect: { namespaceUri: null, prefix: '' } },
  { name: 'BPMN', dialect: BPMN_ACTION_XML },
]

describe.each(DIALECTS)('$name bean actions', ({ dialect }) => {
  const prefix = dialect.prefix

  function parse(xml: string) {
    const namespace = dialect.namespaceUri ? ` xmlns:cf="${dialect.namespaceUri}"` : ''
    const document = new DOMParser().parseFromString(`<root${namespace}>${xml}</root>`, 'text/xml')
    return parseActionElement(document.documentElement.firstElementChild!, dialect)
  }

  test('round-trips the stable bean name independently of class and method', () => {
    const action = parse(
      `<${prefix}action type="bean" bean="inventory" class="com.example.Inventory" method="reserve"/>`
    )

    expect(action).toMatchObject({
      actionType: 'bean',
      bean: 'inventory',
      className: 'com.example.Inventory',
      method: 'reserve',
    })
    const generated = generateActionElementXml(action, '', '  ', dialect)
    expect(generated).toContain('type="bean" bean="inventory"')
    expect(parse(generated)).toEqual(action)
  })

  test('round-trips an independently named bean reconciliation action', () => {
    const action = parse(`<${prefix}action type="bean" bean="inventory"
        class="com.example.Inventory" method="reserve" execution="effect">
      <${prefix}effectPolicy recovery="reconcile" maxAttempts="1"
          maxReconcileAttempts="1" recoveryDelay="PT1S">
        <${prefix}reconcileAction type="bean" bean="inventoryQuery"
            class="com.example.InventoryQuery" method="check"/>
      </${prefix}effectPolicy>
    </${prefix}action>`)

    expect(action.effectPolicy?.reconcileAction).toMatchObject({
      actionType: 'bean',
      bean: 'inventoryQuery',
      className: 'com.example.InventoryQuery',
      method: 'check',
    })
    const generated = generateActionElementXml(action, '', '  ', dialect)
    expect(parse(generated)).toEqual(action)
  })

  const invalidAttributes = [
    ['type="unknown" bean="inventory"', /Unsupported action type "unknown"/],
    ['type="bean" bean="inventory" extra="value"', /action attribute "extra"/],
  ] as const

  test.each(invalidAttributes)('rejects invalid action attributes %s', (attributes, message) => {
    expect(() =>
      parse(`<${prefix}action ${attributes} class="com.example.Inventory" method="reserve"/>`)
    ).toThrow(message)
  })

  test.each(invalidAttributes)(
    'rejects invalid reconciliation attributes %s',
    (attributes, message) => {
      expect(() =>
        parse(`<${prefix}action type="bean" bean="inventory"
            class="com.example.Inventory" method="reserve" execution="effect">
          <${prefix}effectPolicy recovery="reconcile" maxAttempts="1"
              maxReconcileAttempts="1" recoveryDelay="PT1S">
            <${prefix}reconcileAction ${attributes} class="com.example.Query" method="check"/>
          </${prefix}effectPolicy>
        </${prefix}action>`)
      ).toThrow(message)
    }
  )
})
