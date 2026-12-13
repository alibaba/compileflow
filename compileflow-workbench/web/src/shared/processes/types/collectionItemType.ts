/**
 * Suggest an item type only when it follows directly from a declared array or a
 * known single-argument collection. Raw, wildcard, and application collection
 * types still require the author to provide the Java binding contract.
 */
export function suggestCollectionItemType(declaredType: string | undefined): string | undefined {
  const type = declaredType?.trim()
  if (!type) return undefined
  const name = '[A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)*'
  const array = new RegExp(`^(${name})\\s*\\[\\]$`).exec(type)
  if (array) return array[1]
  const collection = new RegExp(
    `^(?:(?:java\\.util\\.)?(?:List|Collection|Set)|(?:java\\.lang\\.)?Iterable)\\s*<\\s*(${name})\\s*>$`
  ).exec(type)
  return collection?.[1]
}
