import { describe, expect, it } from 'vitest'

import { withProcessXmlIdentity } from '../processXmlIdentity'

describe('stored draft XML identity', () => {
  it('rewrites matching participant references without changing unrelated process references', () => {
    const source = `<b:definitions xmlns:b="http://www.omg.org/spec/BPMN/20100524/MODEL">
      <b:process id="old"/>
      <b:collaboration id="collaboration">
        <b:participant id="owner" processRef="old"/>
        <b:participant id="other" processRef="external"/>
      </b:collaboration>
    </b:definitions>`
    const output = withProcessXmlIdentity(source, 'BPMN', 'new', 'New')
    const document = new DOMParser().parseFromString(output, 'application/xml')
    const participants = document.getElementsByTagNameNS(
      'http://www.omg.org/spec/BPMN/20100524/MODEL',
      'participant'
    )
    expect(participants[0].getAttribute('processRef')).toBe('new')
    expect(participants[1].getAttribute('processRef')).toBe('external')
  })
  it('rewrites only QName references in the owning target namespace', () => {
    const source = `<b:definitions xmlns:b="http://www.omg.org/spec/BPMN/20100524/MODEL"
        xmlns:di="http://www.omg.org/spec/BPMN/20100524/DI"
        xmlns:own="urn:own" xmlns:foreign="urn:foreign" targetNamespace="urn:own">
      <b:process id="old"/>
      <b:collaboration id="collaboration">
        <b:participant id="qualified" processRef="own:old"/>
        <b:participant id="external" processRef="foreign:old"/>
        <b:participant id="shadowed" xmlns:own="urn:foreign" processRef="own:old"/>
      </b:collaboration>
      <di:BPMNDiagram id="diagram"><di:BPMNPlane bpmnElement="own:old"/></di:BPMNDiagram>
    </b:definitions>`
    const document = new DOMParser().parseFromString(
      withProcessXmlIdentity(source, 'BPMN', 'new', 'New'),
      'application/xml'
    )
    const participants = Array.from(
      document.getElementsByTagNameNS('http://www.omg.org/spec/BPMN/20100524/MODEL', 'participant')
    )
    expect(participants.map((element) => element.getAttribute('processRef'))).toEqual([
      'own:new',
      'foreign:old',
      'own:old',
    ])
    expect(
      document
        .getElementsByTagNameNS('http://www.omg.org/spec/BPMN/20100524/DI', 'BPMNPlane')[0]
        .getAttribute('bpmnElement')
    ).toBe('own:new')
  })

  it('rewrites a canonical TBBPM root without touching child identities', () => {
    const document = new DOMParser().parseFromString(
      withProcessXmlIdentity('<bpm code="old"><start id="old"/></bpm>', 'TBBPM', 'new', 'New'),
      'application/xml'
    )
    expect(document.documentElement.getAttribute('code')).toBe('new')
    expect(document.documentElement.getAttribute('name')).toBe('New')
    expect(document.documentElement.firstElementChild?.getAttribute('id')).toBe('old')
  })

  it.each([
    ['TBBPM', '<other code="old"/>'],
    ['TBBPM', '<bpm xmlns="urn:foreign" code="old"/>'],
    ['TBBPM', '<bpm/>'],
    ['TBBPM', '<!DOCTYPE bpm><bpm code="old"/>'],
    ['TBBPM', '<bpm code="old">'],
    ['BPMN', '<b:process xmlns:b="http://www.omg.org/spec/BPMN/20100524/MODEL" id="old"/>'],
    [
      'BPMN',
      '<b:definitions xmlns:b="http://www.omg.org/spec/BPMN/20100524/MODEL"><b:process id="old"/><b:process id="other"/></b:definitions>',
    ],
    [
      'BPMN',
      '<b:definitions xmlns:b="http://www.omg.org/spec/BPMN/20100524/MODEL"><wrapper><b:process id="old"/></wrapper></b:definitions>',
    ],
  ] as const)('rejects ambiguous or invalid %s documents', (type, source) => {
    expect(() => withProcessXmlIdentity(source, type, 'new', 'New')).toThrow('Invalid process XML')
  })
})
