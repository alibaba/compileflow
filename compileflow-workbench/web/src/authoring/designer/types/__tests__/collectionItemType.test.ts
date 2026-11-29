import { expect, test } from 'vitest'

import { suggestCollectionItemType } from '../collectionItemType'

test.each([
  ['java.util.List<com.example.Order>', 'com.example.Order'],
  ['List<String>', 'String'],
  ['java.lang.Iterable< java.lang.Long >', 'java.lang.Long'],
  ['java.util.Set<String>', 'String'],
  ['com.example.Order[]', 'com.example.Order'],
  ['int[]', 'int'],
  ['java.util.List', undefined],
  ['List<?>', undefined],
  ['List<? extends Number>', undefined],
  ['List<List<String>>', undefined],
  ['com.example.CustomCollection<String>', undefined],
  ['Map<String, String>', undefined],
  [undefined, undefined],
])('suggests a type for %s only when the declaration is unambiguous', (declared, expected) => {
  expect(suggestCollectionItemType(declared)).toBe(expected)
})
