import { describe, expect, it } from 'vitest'

import { findBuiltInExample, listBuiltInExamples } from '@/shared/api/builtInExamples'

import { exampleXmlFilename, localJavaGuide } from '../localJavaGuide'

describe('local Java instructions', () => {
  it.each(listBuiltInExamples())('uses the actual downloaded XML for $id', (example) => {
    const filename = exampleXmlFilename(example)
    const args = `${example.modelType} ${example.id} "$HOME/Downloads/${filename}"`
    const guide = localJavaGuide(example)
    expect(guide?.check).toBe(`./cf check ${args}`)
    expect(guide?.run).toBe(`./cf run ${args}`)
    expect(guide?.mappedScript).toBe(example.code.includes('qlexpress'))
  })

  it('does not offer bundled commands or outputs for a changed XML, format or identity', () => {
    const greeting = findBuiltInExample('learn.tbbpm.greeting')!
    expect(
      localJavaGuide({ ...greeting, code: greeting.code.replace('World', 'Alice') })
    ).toBeUndefined()
    expect(localJavaGuide({ ...greeting, modelType: 'BPMN' })).toBeUndefined()
    expect(localJavaGuide({ ...greeting, id: 'other' })).toBeUndefined()
  })
})
