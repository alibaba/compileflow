/** Shared lexical checks for FlowRunner files. Call only after JSON.parse validates syntax. */
export const jsonTokens = /"(?:\\.|[^"\\])*"\s*:?|[{}[\]]|-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?/g

// JSON.parse validates syntax but silently collapses duplicate names. FlowRunner rejects them
// even in nested objects. Keep numeric lexemes intact instead of serializing JS numbers.
export function validTokens(json: string, params?: string[], depth = 0) {
  // Blob encodes lone UTF-16 surrogates as replacement characters, changing the supplied JSON.
  if (/[\ud800-\udfff]/u.test(json)) return false
  const stack: (Set<string> | null)[] = []
  // Match Jackson's default nesting, property name and number limits.
  for (const [token] of json.matchAll(jsonTokens)) {
    if (token === '{' || token === '[') {
      stack.push(token === '{' ? new Set() : null)
      if (stack.length + depth > 500) return false
    } else if (token === '}' || token === ']') stack.pop()
    else if (token.endsWith(':')) {
      if (!acceptKey(token, stack[stack.length - 1], stack.length === 1 ? params : undefined))
        return false
    } else if (token[0] !== '"' && !validNumber(token)) return false
  }
  return true
}

function acceptKey(token: string, keys: Set<string> | null, params?: string[]) {
  const key = JSON.parse(token.slice(0, -1)) as string
  if (!keys || key.length > 50_000 || keys.has(key)) return false
  if (params && !params.includes(key)) return false
  keys.add(key)
  return true
}

function validNumber(token: string) {
  if (token.length > 1000) return false
  const [value, exponent] = token.split(/[eE]/)
  if (!exponent) return true
  // The runner reads decimals as BigDecimal. Its exponent and scale must fit a Java int.
  const scale = (value.split('.')[1]?.length ?? 0) - Number(exponent)
  return Math.abs(Number(exponent)) <= 2147483647 && Math.abs(scale) <= 2147483647
}
