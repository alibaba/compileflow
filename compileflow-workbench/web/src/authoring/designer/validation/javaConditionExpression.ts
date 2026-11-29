/**
 * Finds direct Java state mutation in a condition expression.
 *
 * Method purity cannot be proven in the browser, so methods used by
 * conditions must still be treated as read-only by model authors.
 */
export function normalizeJavaConditionExpression(expression: string | undefined): string {
  const value = expression?.trim() ?? ''
  if (value.startsWith('${') || value.startsWith('#{')) {
    throw new Error('Java conditions must use the raw expression body without ${...} or #{...}')
  }
  return value
}

export function findDirectJavaMutation(expression: string | undefined): string | undefined {
  if (!expression?.trim()) return undefined
  const translated = translateUnicodeEscapes(expression)
  return translated === undefined ? 'unicode escape' : findMutationInTranslatedCode(translated)
}

// Java lexical translation follows JLS 3.3, including eligible backslashes.
function translateUnicodeEscapes(expression: string): string | undefined {
  if (!expression.includes('\\u')) return expression
  let result = ''
  let backslashes = 0
  let previousEscape = false
  for (let index = 0; index < expression.length;) {
    let current = expression[index++]
    let translated = false
    if (
      current === '\\' &&
      (previousEscape || backslashes % 2 === 0) &&
      expression[index] === 'u'
    ) {
      while (expression[index] === 'u') index += 1
      const hex = expression.slice(index, index + 4)
      if (!/^[0-9a-fA-F]{4}$/.test(hex)) return undefined
      current = String.fromCharCode(Number.parseInt(hex, 16))
      index += 4
      translated = true
    }
    result += current
    backslashes = current === '\\' ? backslashes + 1 : 0
    previousEscape = translated
  }
  return result
}

function findMutationInTranslatedCode(expression: string): string | undefined {
  let index = 0
  while (index < expression.length) {
    const skipped = skipNonCode(expression, index)
    if (skipped !== index) {
      index = skipped
      continue
    }
    const operator = mutationOperatorAt(expression, index)
    if (operator) return operator
    index += 1
  }
  return undefined
}

export type JavaConditionIssue =
  { kind: 'empty' | 'delimiters' | 'wrapper' } | { kind: 'mutation'; operator: string }

/** Conservative lexical feedback only. Java compilation remains the syntax/type authority. */
export function checkJavaConditionExpression(expression: string): JavaConditionIssue | undefined {
  if (!expression.trim()) return { kind: 'empty' }
  if (/^\s*[$#]\{/.test(expression)) return { kind: 'wrapper' }
  const translated = translateUnicodeEscapes(expression)
  if (translated === undefined) return { kind: 'mutation', operator: 'unicode escape' }
  const mutation = findMutationInTranslatedCode(translated)
  if (mutation) return { kind: 'mutation', operator: mutation }
  expression = translated
  const stack: string[] = []
  const pairs: Record<string, string> = { ')': '(', ']': '[', '}': '{' }
  for (let index = 0; index < expression.length;) {
    const skipped = skipNonCode(expression, index)
    if (skipped !== index) {
      index = skipped
      continue
    }
    const character = expression[index]
    if ('([{'.includes(character)) stack.push(character)
    else if (pairs[character] && stack.pop() !== pairs[character]) return { kind: 'delimiters' }
    index += 1
  }
  return stack.length ? { kind: 'delimiters' } : undefined
}

function mutationOperatorAt(expression: string, index: number): string | undefined {
  const operators = [
    '>>>=',
    '<<=',
    '>>=',
    '++',
    '--',
    '+=',
    '-=',
    '*=',
    '/=',
    '%=',
    '&=',
    '|=',
    '^=',
  ]
  const compound = operators.find((operator) => expression.startsWith(operator, index))
  if (compound) return compound
  if (expression[index] !== '=') return undefined

  const previous = expression[index - 1]
  const next = expression[index + 1]
  return previous === '=' ||
    previous === '!' ||
    previous === '<' ||
    previous === '>' ||
    next === '='
    ? undefined
    : '='
}

function skipNonCode(expression: string, index: number): number {
  const current = expression[index]
  const next = expression[index + 1]
  if (current === '/' && next === '/') return skipLineComment(expression, index + 2)
  if (current === '/' && next === '*') return skipBlockComment(expression, index + 2)
  if (current === '"' || current === "'") return skipJavaLiteral(expression, index, current)
  return index
}

function skipLineComment(expression: string, index: number): number {
  while (index < expression.length && expression[index] !== '\n' && expression[index] !== '\r') {
    index += 1
  }
  return index
}

function skipBlockComment(expression: string, index: number): number {
  const end = expression.indexOf('*/', index)
  return end < 0 ? expression.length : end + 2
}

function skipJavaLiteral(expression: string, start: number, delimiter: string): number {
  const textBlock =
    delimiter === '"' && expression[start + 1] === '"' && expression[start + 2] === '"'
  let index = start + (textBlock ? 3 : 1)
  while (index < expression.length) {
    if (textBlock && expression.startsWith('"""', index) && !isEscaped(expression, index)) {
      return index + 3
    }
    if (!textBlock && expression[index] === delimiter && !isEscaped(expression, index)) {
      return index + 1
    }
    index += 1
  }
  return expression.length
}

function isEscaped(expression: string, index: number): boolean {
  let slashCount = 0
  for (let cursor = index - 1; cursor >= 0 && expression[cursor] === '\\'; cursor -= 1) {
    slashCount += 1
  }
  return slashCount % 2 !== 0
}
