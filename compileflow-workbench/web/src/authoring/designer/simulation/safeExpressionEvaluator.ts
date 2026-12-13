import type { ProcessVariable } from '@/shared/processes/types/flowDefinition'

type TokenType = 'number' | 'string' | 'identifier' | 'operator' | 'punctuation' | 'eof'

interface Token {
  type: TokenType
  value: string
}

type Variables = ReadonlyMap<string, unknown> | Record<string, unknown>
type EvaluationMode = 'script-preview' | 'java-condition'
type JavaReferenceKind = 'string' | 'character' | 'boolean'
type JavaNumericKind = 'byte' | 'short' | 'int' | 'long' | 'float' | 'double'
type JavaContainerKind = 'list' | 'map' | 'array'

// Only the exact declarations needed by supported condition operations are known.
// Collection element types and custom classes are deliberately not inferred.
const JAVA_REFERENCE_KINDS = new Map<string, JavaReferenceKind>([
  ['String', 'string'],
  ['java.lang.String', 'string'],
  ['char', 'character'],
  ['Character', 'character'],
  ['java.lang.Character', 'character'],
  ['boolean', 'boolean'],
  ['Boolean', 'boolean'],
  ['java.lang.Boolean', 'boolean'],
])

const JAVA_NUMERIC_KINDS = new Map<string, JavaNumericKind>([
  ['byte', 'byte'],
  ['Byte', 'byte'],
  ['java.lang.Byte', 'byte'],
  ['short', 'short'],
  ['Short', 'short'],
  ['java.lang.Short', 'short'],
  ['int', 'int'],
  ['Integer', 'int'],
  ['java.lang.Integer', 'int'],
  ['long', 'long'],
  ['Long', 'long'],
  ['java.lang.Long', 'long'],
  ['float', 'float'],
  ['Float', 'float'],
  ['java.lang.Float', 'float'],
  ['double', 'double'],
  ['Double', 'double'],
  ['java.lang.Double', 'double'],
])
const JAVA_INTEGER_RANGES = {
  byte: [-128, 127],
  short: [-32768, 32767],
  int: [-2147483648, 2147483647],
  long: [Number.MIN_SAFE_INTEGER, Number.MAX_SAFE_INTEGER],
} as const

const MAX_EXPRESSION_LENGTH = 10_000
const MAX_TOKENS = 512
const UNEVALUATED = Symbol('unevaluated preview value')
const THREE_CHAR_OPERATORS = new Set(['===', '!=='])
const TWO_CHAR_OPERATORS = new Set(['&&', '||', '>=', '<=', '==', '!='])
const ONE_CHAR_OPERATORS = new Set(['>', '<', '+', '-', '*', '/', '%', '!'])
const PUNCTUATION = new Set(['(', ')', '.', ','])
const DANGEROUS_MEMBER_NAMES = new Set(['__proto__', 'constructor', 'prototype'])
const FUNCTION_ARITIES = new Map<string, number>([
  ['contains', 2],
  ['isEmpty', 1],
  ['isNotEmpty', 1],
  ['length', 1],
  ['parseDouble', 1],
  ['parseFloat', 1],
  ['parseInt', 1],
  ['toLowerCase', 1],
  ['toUpperCase', 1],
])
const METHOD_SIGNATURES = new Map<string, { arity: number; javaPrimitive: boolean }>([
  ['contains', { arity: 1, javaPrimitive: true }],
  ['containsKey', { arity: 1, javaPrimitive: true }],
  ['containsValue', { arity: 1, javaPrimitive: true }],
  ['endsWith', { arity: 1, javaPrimitive: true }],
  ['equals', { arity: 1, javaPrimitive: true }],
  ['get', { arity: 1, javaPrimitive: false }],
  ['isEmpty', { arity: 0, javaPrimitive: true }],
  ['length', { arity: 0, javaPrimitive: true }],
  ['size', { arity: 0, javaPrimitive: true }],
  ['startsWith', { arity: 1, javaPrimitive: true }],
  ['toLowerCase', { arity: 0, javaPrimitive: false }],
  ['toUpperCase', { arity: 0, javaPrimitive: false }],
])
const METHOD_ARITIES = new Map(
  [...METHOD_SIGNATURES].map(([name, signature]) => [name, signature.arity])
)
const ALLOWED_FUNCTIONS = new Set(FUNCTION_ARITIES.keys())
const ALLOWED_METHODS = new Set(METHOD_ARITIES.keys())

export class SafeExpressionError extends Error {
  constructor(message: string) {
    super(message)
    this.name = 'SafeExpressionError'
  }
}

function normalizeProcessExpression(expression: string): string {
  const trimmed = expression.trim()
  return trimmed.startsWith('${') && trimmed.endsWith('}') ? trimmed.slice(2, -1).trim() : trimmed
}

export function evaluateSafeExpression(expression: string, variables: Variables = {}): unknown {
  return evaluate(expression, variables, 'script-preview')
}

/**
 * Evaluates the deliberately small Java subset supported by browser simulation.
 *
 * Unsupported or type-ambiguous Java constructs fail closed. The generated
 * source compiled by javac remains authoritative for full Java semantics.
 */
export function evaluateSafeJavaCondition(
  expression: string,
  variables: Variables = {},
  declarations: readonly Pick<ProcessVariable, 'name' | 'type'>[] = []
): boolean {
  const value = evaluate(expression, variables, 'java-condition', declarations)
  if (typeof value !== 'boolean') {
    throw new SafeExpressionError('Java condition must evaluate to boolean')
  }
  return value
}

function evaluate(
  expression: string,
  variables: Variables,
  mode: EvaluationMode,
  declarations: readonly Pick<ProcessVariable, 'name' | 'type'>[] = []
): unknown {
  if (typeof expression !== 'string' || expression.length > MAX_EXPRESSION_LENGTH) {
    throw new SafeExpressionError(
      `Expression must contain at most ${MAX_EXPRESSION_LENGTH} characters`
    )
  }
  // Java's lexical whitespace excludes Unicode spacing and line separator characters.
  const trimmed =
    mode === 'java-condition'
      ? expression.replace(/^[ \t\f\r\n]+|[ \t\f\r\n]+$/g, '')
      : expression.trim()
  if (mode === 'java-condition' && (trimmed.startsWith('${') || trimmed.startsWith('#{'))) {
    throw new SafeExpressionError(
      'Java conditions must use the raw expression body without ${...} or #{...} wrappers'
    )
  }
  const normalized = mode === 'script-preview' ? normalizeProcessExpression(trimmed) : trimmed
  if (!normalized) {
    throw new SafeExpressionError('Expression is empty')
  }
  const value = new Parser(tokenize(normalized, mode), variables, mode, declarations).parse()
  if (typeof value === 'number') toFiniteNumber(value, mode)
  return value
}

function tokenize(input: string, mode: EvaluationMode): Token[] {
  const tokens: Token[] = []
  const whitespace = mode === 'java-condition' ? /[ \t\f\r\n]/ : /\s/
  let index = 0

  while (index < input.length) {
    const char = input[index]
    if (whitespace.test(char)) {
      index += 1
      continue
    }

    if (char === '"' || char === "'") {
      if (mode === 'java-condition' && char === "'") {
        throw new SafeExpressionError('Java character literals are outside the preview subset')
      }
      const parsed = readString(input, index)
      tokens.push({ type: 'string', value: parsed.value })
      index = parsed.nextIndex
      continue
    }

    if (/\d/.test(char) || (char === '.' && /\d/.test(input[index + 1] ?? ''))) {
      const parsed = readNumber(input, index)
      validateNumericLiteral(parsed.value, mode)
      tokens.push({ type: 'number', value: parsed.value })
      index = parsed.nextIndex
      continue
    }

    if (/[A-Za-z_$]/.test(char)) {
      const parsed = readIdentifier(input, index)
      tokens.push({ type: 'identifier', value: parsed.value })
      index = parsed.nextIndex
      continue
    }

    const symbol = readSymbol(input, index, mode)
    if (symbol) {
      tokens.push(symbol.token)
      index = symbol.nextIndex
      continue
    }

    throw new SafeExpressionError(`Unsupported expression character: ${char}`)
  }

  tokens.push({ type: 'eof', value: '' })
  if (tokens.length > MAX_TOKENS) {
    throw new SafeExpressionError(`Expression contains more than ${MAX_TOKENS} tokens`)
  }
  return tokens
}

function validateNumericLiteral(value: string, mode: EvaluationMode): void {
  if (mode === 'java-condition' && /^0\d/.test(value)) {
    throw new SafeExpressionError(
      'Java leading-zero numeric literals are outside the preview subset'
    )
  }
  const numberValue = toFiniteNumber(Number(value), mode)
  if (mode === 'java-condition' && numberValue === 0 && /[1-9]/.test(value)) {
    throw new SafeExpressionError('Java floating-point literal is too small to represent')
  }
}

function readSymbol(
  input: string,
  index: number,
  mode: EvaluationMode
): { token: Token; nextIndex: number } | null {
  const threeChar = input.slice(index, index + 3)
  if (THREE_CHAR_OPERATORS.has(threeChar)) {
    return { token: { type: 'operator', value: threeChar }, nextIndex: index + 3 }
  }

  const twoChar = input.slice(index, index + 2)
  if (mode === 'java-condition' && twoChar === '--') {
    throw new SafeExpressionError('Java decrement is outside the preview subset')
  }
  if (TWO_CHAR_OPERATORS.has(twoChar)) {
    return { token: { type: 'operator', value: twoChar }, nextIndex: index + 2 }
  }

  const char = input[index]
  if (ONE_CHAR_OPERATORS.has(char)) {
    return { token: { type: 'operator', value: char }, nextIndex: index + 1 }
  }
  if (PUNCTUATION.has(char)) {
    return { token: { type: 'punctuation', value: char }, nextIndex: index + 1 }
  }
  return null
}

function readString(input: string, start: number): { value: string; nextIndex: number } {
  const quote = input[start]
  let value = ''
  let index = start + 1
  while (index < input.length) {
    const char = input[index]
    if (char === '\n' || char === '\r') {
      throw new SafeExpressionError('Line breaks must be escaped inside string literals')
    }
    if (char === quote) {
      return { value, nextIndex: index + 1 }
    }
    if (char === '\\') {
      const escaped = input[index + 1]
      if (escaped === undefined) {
        break
      }
      value += readEscape(escaped)
      index += 2
      continue
    }
    value += char
    index += 1
  }
  throw new SafeExpressionError('Unterminated string literal')
}

function readEscape(char: string): string {
  if (char === 'n') return '\n'
  if (char === 'r') return '\r'
  if (char === 't') return '\t'
  if (char === 'b') return '\b'
  if (char === 'f') return '\f'
  if (char === '\\' || char === '"' || char === "'") return char
  throw new SafeExpressionError(`Unsupported string escape: \\${char}`)
}

function readNumber(input: string, start: number): { value: string; nextIndex: number } {
  let index = start
  while (index < input.length && /[\d.]/.test(input[index])) {
    index += 1
  }
  const value = input.slice(start, index)
  if (!/^(?:\d+\.?\d*|\.\d+)$/.test(value)) {
    throw new SafeExpressionError(`Invalid numeric literal: ${value}`)
  }
  return { value, nextIndex: index }
}

function readIdentifier(input: string, start: number): { value: string; nextIndex: number } {
  let index = start
  while (index < input.length && /[A-Za-z0-9_$]/.test(input[index])) {
    index += 1
  }
  return { value: input.slice(start, index), nextIndex: index }
}

interface ParsedValue {
  value: unknown
  /** True only when this expression itself produces a Java primitive. */
  javaPrimitive: boolean
  javaReferenceKind?: JavaReferenceKind
  javaNumericKind?: JavaNumericKind
  javaContainerKind?: JavaContainerKind
}

function parsedValue(
  value: unknown,
  javaPrimitive = false,
  javaReferenceKind?: JavaReferenceKind,
  javaNumericKind?: JavaNumericKind,
  javaContainerKind?: JavaContainerKind
): ParsedValue {
  return { value, javaPrimitive, javaReferenceKind, javaNumericKind, javaContainerKind }
}

function knownJavaContainerKind(type: string): JavaContainerKind | undefined {
  if (type.endsWith('[]')) return 'array'
  // Only the outer declaration matters for these operations; key and element types remain unknown.
  const rawType = type.split('<', 1)[0].trim()
  if (['java.util.List', 'java.util.ArrayList', 'java.util.LinkedList'].includes(rawType))
    return 'list'
  if (
    ['java.util.Map', 'java.util.HashMap', 'java.util.LinkedHashMap', 'java.util.TreeMap'].includes(
      rawType
    )
  )
    return 'map'
  return undefined
}

class Parser {
  private position = 0
  private readonly variableTypes: ReadonlyMap<string, string>

  constructor(
    private readonly tokens: Token[],
    private readonly variables: Variables,
    private readonly mode: EvaluationMode,
    declarations: readonly Pick<ProcessVariable, 'name' | 'type'>[]
  ) {
    this.variableTypes = new Map(declarations.map(({ name, type }) => [name, type.trim()]))
  }

  parse(): unknown {
    const result = this.parseOr(true)
    this.expect('eof')
    if (this.mode === 'java-condition') this.validateBoolean(result)
    return result.value
  }

  private parseOr(evaluate: boolean): ParsedValue {
    let left = this.parseAnd(evaluate)
    while (this.matchOperator('||')) {
      this.validateBoolean(left)
      const shortCircuited = evaluate && toBoolean(left.value)
      const right = this.parseAnd(evaluate && !shortCircuited)
      this.validateBoolean(right)
      left = parsedValue(evaluate ? shortCircuited || toBoolean(right.value) : false, true)
    }
    return left
  }

  private parseAnd(evaluate: boolean): ParsedValue {
    let left = this.parseEquality(evaluate)
    while (this.matchOperator('&&')) {
      this.validateBoolean(left)
      const shortCircuited = evaluate && !toBoolean(left.value)
      const right = this.parseEquality(evaluate && !shortCircuited)
      this.validateBoolean(right)
      left = parsedValue(evaluate ? !shortCircuited && toBoolean(right.value) : false, true)
    }
    return left
  }

  private parseEquality(evaluate: boolean): ParsedValue {
    let left = this.parseRelational(evaluate)
    while (
      this.current().type === 'operator' &&
      ['==', '!=', '===', '!=='].includes(this.current().value)
    ) {
      const operator = this.advance().value
      const right = this.parseRelational(evaluate)
      if (this.mode === 'java-condition' && (operator === '===' || operator === '!==')) {
        throw new SafeExpressionError(`Operator ${operator} is not valid Java`)
      }
      // Java validates equality types even when short-circuiting skips evaluation.
      const equal =
        this.mode === 'java-condition'
          ? javaConditionEqual(left, right)
          : evaluate && equalValues(left.value, right.value, operator)
      left = parsedValue(
        evaluate ? (operator === '!=' || operator === '!==' ? !equal : equal) : false,
        true
      )
    }
    return left
  }

  private parseRelational(evaluate: boolean): ParsedValue {
    let left = this.parseAdditive(evaluate)
    while (
      this.current().type === 'operator' &&
      ['>', '>=', '<', '<='].includes(this.current().value)
    ) {
      const operator = this.advance().value
      const right = this.parseAdditive(evaluate)
      const value =
        this.mode === 'java-condition'
          ? compareJavaNumbers(left, right, operator)
          : evaluate && compareValues(left.value, right.value, operator)
      left = parsedValue(evaluate ? value : false, true)
    }
    return left
  }

  private parseAdditive(evaluate: boolean): ParsedValue {
    let left = this.parseMultiplicative(evaluate)
    while (this.current().type === 'operator' && ['+', '-'].includes(this.current().value)) {
      const operator = this.advance().value
      const right = this.parseMultiplicative(evaluate)
      if (this.mode === 'java-condition') {
        throw new SafeExpressionError(
          `Java arithmetic operator ${operator} is type-dependent and cannot be simulated safely`
        )
      }
      let value: unknown = UNEVALUATED
      if (evaluate) {
        if (operator === '+') {
          value =
            typeof left.value === 'string' || typeof right.value === 'string'
              ? `${toDisplayValue(left.value, this.mode)}${toDisplayValue(right.value, this.mode)}`
              : toFiniteNumber(left.value, this.mode) + toFiniteNumber(right.value, this.mode)
        } else {
          value = toFiniteNumber(left.value, this.mode) - toFiniteNumber(right.value, this.mode)
        }
        if (typeof value === 'number') toFiniteNumber(value, this.mode)
      }
      left = parsedValue(value)
    }
    return left
  }

  private parseMultiplicative(evaluate: boolean): ParsedValue {
    let left = this.parseUnary(evaluate)
    while (this.current().type === 'operator' && ['*', '/', '%'].includes(this.current().value)) {
      const operator = this.advance().value
      const rightValue = this.parseUnary(evaluate)
      if (this.mode === 'java-condition') {
        throw new SafeExpressionError(
          `Java arithmetic operator ${operator} is type-dependent and cannot be simulated safely`
        )
      }
      let value: unknown = UNEVALUATED
      if (evaluate) {
        const right = toFiniteNumber(rightValue.value, this.mode)
        if ((operator === '/' || operator === '%') && right === 0) {
          throw new SafeExpressionError('Division by zero is not allowed')
        }
        if (operator === '*') value = toFiniteNumber(left.value, this.mode) * right
        if (operator === '/') value = toFiniteNumber(left.value, this.mode) / right
        if (operator === '%') value = toFiniteNumber(left.value, this.mode) % right
        toFiniteNumber(value, this.mode)
      }
      left = parsedValue(value)
    }
    return left
  }

  private parseUnary(evaluate: boolean): ParsedValue {
    if (this.matchOperator('!')) {
      const operand = this.parseUnary(evaluate)
      this.validateBoolean(operand)
      return parsedValue(evaluate ? !toBoolean(operand.value) : false, true)
    }
    if (this.matchOperator('-')) {
      if (this.mode === 'java-condition') {
        const literal = this.current()
        if (
          literal.type !== 'number' ||
          (!literal.value.includes('.') && Number(literal.value) > 2147483648)
        ) {
          throw new SafeExpressionError(
            'Java unary minus supports only safe direct numeric literals in browser simulation'
          )
        }
        this.advance()
        return parsedValue(evaluate ? -toFiniteNumber(Number(literal.value), this.mode) : 0, true)
      }
      const operand = this.parseUnary(evaluate)
      return parsedValue(evaluate ? -toFiniteNumber(operand.value, this.mode) : UNEVALUATED, true)
    }
    return this.parsePostfix(evaluate)
  }

  private parsePostfix(evaluate: boolean): ParsedValue {
    let result = this.parsePrimary(evaluate)
    while (this.matchPunctuation('.')) {
      const name = this.expect('identifier').value
      validateMemberName(name)
      if (this.matchPunctuation('(')) {
        const args = this.parseArguments(evaluate)
        validateCallSignature(name, args, ALLOWED_METHODS, METHOD_ARITIES, 'method')
        if (this.mode === 'java-condition') validateJavaReferenceMethod(name, result, args)
        let value: unknown
        if (evaluate) {
          value = callMethod(name, result, args, this.mode)
        } else {
          if (this.mode === 'java-condition') {
            validateSkippedJavaMethod(
              name,
              result.value,
              args.map((argument) => argument.value)
            )
          }
          value = skippedCallValue(name)
        }
        result = parsedValue(value, METHOD_SIGNATURES.get(name)!.javaPrimitive)
      } else {
        if (this.mode === 'java-condition' && name !== 'length') {
          throw new SafeExpressionError(
            `Java object field access cannot be simulated safely in the browser: ${name}`
          )
        }
        if (this.mode === 'java-condition') {
          requireJavaContainerEvidence('length', result, ['array'])
        }
        result = parsedValue(
          evaluate
            ? readMember(result.value, name, this.mode)
            : this.mode === 'java-condition'
              ? 0
              : UNEVALUATED,
          this.mode === 'java-condition'
        )
      }
    }
    return result
  }

  private parsePrimary(evaluate: boolean): ParsedValue {
    const token = this.current()
    if (token.type === 'number') {
      if (
        this.mode === 'java-condition' &&
        !token.value.includes('.') &&
        Number(token.value) > 2147483647
      ) {
        throw new SafeExpressionError('Java integer literal exceeds int range')
      }
      this.advance()
      return parsedValue(Number(token.value), true)
    }
    if (token.type === 'string') {
      this.advance()
      return parsedValue(token.value, false, 'string')
    }
    if (token.type === 'identifier') {
      this.advance()
      if (this.matchPunctuation('(')) {
        const args = this.parseArguments(evaluate)
        if (this.mode === 'java-condition') {
          throw new SafeExpressionError(
            `Unqualified function calls are not supported in Java condition simulation: ${token.value}`
          )
        }
        validateCallSignature(token.value, args, ALLOWED_FUNCTIONS, FUNCTION_ARITIES, 'function')
        return parsedValue(
          evaluate
            ? callFunction(
                token.value,
                args.map((argument) => argument.value)
              )
            : skippedCallValue(token.value)
        )
      }
      validateMemberName(token.value)
      const declaredType = this.variableTypes.get(token.value) ?? ''
      return parsedValue(
        evaluate ? this.resolveIdentifier(token.value) : this.skippedIdentifier(token.value),
        token.value === 'true' || token.value === 'false',
        JAVA_REFERENCE_KINDS.get(declaredType),
        JAVA_NUMERIC_KINDS.get(declaredType),
        knownJavaContainerKind(declaredType)
      )
    }
    if (this.matchPunctuation('(')) {
      const result = this.parseOr(evaluate)
      this.expect('punctuation', ')')
      return result
    }
    throw new SafeExpressionError(`Unexpected token: ${token.value || token.type}`)
  }

  private parseArguments(evaluate: boolean): ParsedValue[] {
    const args: ParsedValue[] = []
    if (this.matchPunctuation(')')) {
      return args
    }
    do {
      args.push(this.parseOr(evaluate))
    } while (this.matchPunctuation(','))
    this.expect('punctuation', ')')
    return args
  }

  private resolveIdentifier(name: string): unknown {
    validateMemberName(name)
    if (name === 'true') return true
    if (name === 'false') return false
    if (name === 'null') return null
    if (name === 'undefined') {
      if (this.mode === 'java-condition') {
        throw new SafeExpressionError('undefined is not a Java literal')
      }
      return undefined
    }
    this.assertIdentifierKnown(name)
    if (this.variables instanceof Map) {
      return this.variables.get(name)
    }
    return Object.prototype.hasOwnProperty.call(this.variables, name)
      ? (this.variables as Record<string, unknown>)[name]
      : undefined
  }

  private validateBoolean(value: ParsedValue): void {
    if (this.mode === 'java-condition') {
      javaBooleanOperand(value)
      return
    }
    if (value.value === UNEVALUATED)
      throw new SafeExpressionError('Cannot establish the boolean type of a skipped expression')
    toBoolean(value.value)
  }

  private skippedIdentifier(name: string): unknown {
    if (name === 'true') return true
    if (name === 'false') return false
    if (name === 'null') return null
    if (name === 'undefined' && this.mode === 'java-condition') {
      throw new SafeExpressionError('undefined is not a Java literal')
    }
    this.assertIdentifierKnown(name)
    const value =
      this.variables instanceof Map
        ? this.variables.get(name)
        : Object.getOwnPropertyDescriptor(this.variables, name)?.value
    return value == null ? UNEVALUATED : value
  }

  private assertIdentifierKnown(name: string): void {
    if (name === 'true' || name === 'false' || name === 'null') return
    if (name === 'undefined' && this.mode !== 'java-condition') return
    const known =
      this.variables instanceof Map
        ? this.variables.has(name)
        : Object.prototype.hasOwnProperty.call(this.variables, name)
    if (!known && this.mode === 'java-condition') {
      throw new SafeExpressionError(`Unknown Java condition variable: ${name}`)
    }
  }

  private matchOperator(value: string): boolean {
    if (this.current().type === 'operator' && this.current().value === value) {
      this.position += 1
      return true
    }
    return false
  }

  private matchPunctuation(value: string): boolean {
    if (this.current().type === 'punctuation' && this.current().value === value) {
      this.position += 1
      return true
    }
    return false
  }

  private expect(type: TokenType, value?: string): Token {
    const token = this.current()
    if (token.type !== type || (value !== undefined && token.value !== value)) {
      throw new SafeExpressionError(`Expected ${value ?? type}`)
    }
    return this.advance()
  }

  private current(): Token {
    return this.tokens[this.position]
  }

  private advance(): Token {
    const token = this.tokens[this.position]
    this.position += 1
    return token
  }
}

function callFunction(name: string, args: unknown[]): unknown {
  validateCallable(name, ALLOWED_FUNCTIONS, 'function')
  switch (name) {
    case 'contains':
      requireArity(name, args, 2)
      return containsValue(args[0], args[1])
    case 'isEmpty':
      requireArity(name, args, 1)
      return isEmpty(args[0])
    case 'isNotEmpty':
      requireArity(name, args, 1)
      return !isEmpty(args[0])
    case 'length':
      requireArity(name, args, 1)
      return readLength(args[0])
    case 'toUpperCase':
      requireArity(name, args, 1)
      return String(args[0] ?? '').toUpperCase()
    case 'toLowerCase':
      requireArity(name, args, 1)
      return String(args[0] ?? '').toLowerCase()
    case 'parseInt':
      requireArity(name, args, 1)
      return parseInteger(args[0])
    case 'parseDouble':
    case 'parseFloat':
      requireArity(name, args, 1)
      return toFiniteNumber(args[0])
    default:
      throw new SafeExpressionError(`Unsupported function: ${name}`)
  }
}

type MethodHandler = (target: unknown, args: unknown[]) => unknown

const PREVIEW_METHOD_HANDLERS: Readonly<Record<string, MethodHandler>> = {
  contains: (target, args) => containsValue(target, args[0]),
  containsKey: (target, args) => hasOwnMember(target, args[0]),
  containsValue: (target, args) => objectValues(target).some((value) => looseEqual(value, args[0])),
  startsWith: (target, args) => String(target ?? '').startsWith(String(args[0] ?? '')),
  endsWith: (target, args) => String(target ?? '').endsWith(String(args[0] ?? '')),
  toUpperCase: (target) => String(target ?? '').toUpperCase(),
  toLowerCase: (target) => String(target ?? '').toLowerCase(),
  equals: (target, args) => looseEqual(target, args[0]),
  get: (target, args) => readMapValue(target, args[0], undefined),
  isEmpty: (target) => isEmpty(target),
  length: (target) => readLength(target),
  size: (target) => readLength(target),
}

type JavaMethodHandler = (target: ParsedValue, args: ParsedValue[]) => unknown

const JAVA_METHOD_HANDLERS: Readonly<Record<string, JavaMethodHandler>> = {
  equals: (target, args) => javaObjectEquals(target, args[0]),
  contains: (target, args) => javaStringArgumentMethod('contains', target.value, args[0].value),
  startsWith: (target, args) => javaStringArgumentMethod('startsWith', target.value, args[0].value),
  endsWith: (target, args) => javaStringArgumentMethod('endsWith', target.value, args[0].value),
  toUpperCase: (target) => javaStringNoArgumentMethod('toUpperCase', target.value),
  toLowerCase: (target) => javaStringNoArgumentMethod('toLowerCase', target.value),
  length: (target) => javaStringNoArgumentMethod('length', target.value),
  size: (target) => javaSize(target.value),
  isEmpty: (target) => javaIsEmpty(target.value),
}

function callMethod(
  name: string,
  target: ParsedValue,
  args: ParsedValue[],
  mode: EvaluationMode
): unknown {
  validateCallable(name, ALLOWED_METHODS, 'method')
  if (mode === 'java-condition') return callJavaConditionMethod(name, target, args)
  const handler = PREVIEW_METHOD_HANDLERS[name]
  if (!handler) throw new SafeExpressionError(`Unsupported method: ${name}`)
  return handler(
    target.value,
    args.map((argument) => argument.value)
  )
}

function callJavaConditionMethod(name: string, target: ParsedValue, args: ParsedValue[]): unknown {
  if (target.value == null) {
    throw new SafeExpressionError(`Java method ${name} cannot be invoked on null`)
  }
  const handler = JAVA_METHOD_HANDLERS[name]
  if (!handler) {
    throw new SafeExpressionError(`Unsupported Java condition method: ${name}`)
  }
  return handler(target, args)
}

function validateJavaReferenceMethod(name: string, target: ParsedValue, args: ParsedValue[]): void {
  if (name === 'get') {
    throw new SafeExpressionError(
      'Java Map.get requires key types unavailable in browser simulation'
    )
  }
  if (name === 'size') {
    requireJavaContainerEvidence(name, target, ['list'])
    return
  }
  if (name === 'isEmpty' && target.javaReferenceKind !== 'string') {
    requireJavaContainerEvidence(name, target, ['list', 'map'])
    return
  }
  if (name === 'equals') {
    requireJavaEqualityEvidence(target, true)
    requireJavaEqualityEvidence(args[0], false)
    return
  }
  if (
    name === 'containsKey' ||
    name === 'containsValue' ||
    (name === 'contains' && target.javaReferenceKind !== 'string')
  ) {
    throw new SafeExpressionError(
      'Java collection equality requires element or key types unavailable in browser simulation'
    )
  }
  if (
    [
      'contains',
      'startsWith',
      'endsWith',
      'toUpperCase',
      'toLowerCase',
      'length',
      'isEmpty',
    ].includes(name)
  ) {
    requireJavaStringEvidence(name, target)
    if (args.length && args[0].value !== null) requireJavaStringEvidence(name, args[0])
  }
}

function requireJavaStringEvidence(name: string, value: ParsedValue): void {
  if (value.javaReferenceKind !== 'string') {
    throw new SafeExpressionError(
      `Java method ${name} requires a String literal or a declared String variable in browser simulation`
    )
  }
  if (value.value !== UNEVALUATED && value.value != null) requireStringTarget(name, value.value)
}

function requireJavaContainerEvidence(
  name: string,
  target: ParsedValue,
  supported: readonly JavaContainerKind[]
): void {
  const kind = target.javaContainerKind
  if (!kind || !supported.includes(kind)) {
    throw new SafeExpressionError(
      `Java ${name} requires a declared ${supported.join(' or ')}; unsupported receiver types cannot be recovered from JSON`
    )
  }
  if (target.value === UNEVALUATED || target.value == null) return
  const shapeMatches = kind === 'map' ? isPlainObject(target.value) : Array.isArray(target.value)
  if (!shapeMatches)
    throw new SafeExpressionError(`Browser value does not match declared Java ${kind}`)
}

function requireJavaEqualityEvidence(value: ParsedValue, receiver: boolean): void {
  if (!receiver && (value.value === null || value.javaPrimitive)) return
  if (!value.javaReferenceKind) {
    throw new SafeExpressionError(
      'Java equals requires known String, Character, or Boolean types; unknown references cannot be simulated'
    )
  }
}

function javaStringArgumentMethod(
  name: 'contains' | 'startsWith' | 'endsWith',
  target: unknown,
  argument: unknown
): boolean {
  requireStringTarget(name, target)
  requireStringArgument(name, argument)
  if (name === 'contains') return target.includes(argument)
  return name === 'startsWith' ? target.startsWith(argument) : target.endsWith(argument)
}

function javaStringNoArgumentMethod(
  name: 'toUpperCase' | 'toLowerCase' | 'length',
  target: unknown
): unknown {
  requireStringTarget(name, target)
  if (name === 'toUpperCase') return target.toUpperCase()
  if (name === 'toLowerCase') return target.toLowerCase()
  return target.length
}

function javaSize(target: unknown): number {
  if (Array.isArray(target)) return target.length
  throw unsupportedTarget('size', target)
}

function javaIsEmpty(target: unknown): boolean {
  if (typeof target === 'string' || Array.isArray(target)) return target.length === 0
  if (isPlainObject(target)) return Object.keys(target).length === 0
  throw unsupportedTarget('isEmpty', target)
}

function validateCallable(name: string, allowed: ReadonlySet<string>, kind: string): void {
  validateMemberName(name)
  if (!allowed.has(name)) {
    throw new SafeExpressionError(`Unsupported ${kind}: ${name}`)
  }
}

function validateCallSignature(
  name: string,
  args: unknown[],
  allowed: ReadonlySet<string>,
  arities: ReadonlyMap<string, number>,
  kind: string
): void {
  validateCallable(name, allowed, kind)
  const expected = arities.get(name)
  if (expected === undefined) {
    throw new SafeExpressionError(`Unsupported ${kind}: ${name}`)
  }
  requireArity(name, args, expected)
}

function validateMemberName(name: string): void {
  if (DANGEROUS_MEMBER_NAMES.has(name)) {
    throw new SafeExpressionError(`Unsafe member name: ${name}`)
  }
}

function requireArity(name: string, args: unknown[], expected: number): void {
  if (args.length !== expected) {
    throw new SafeExpressionError(`${name} expects ${expected} argument(s)`)
  }
}

function readMember(target: unknown, name: string, mode: EvaluationMode): unknown {
  if (target == null) {
    if (mode === 'java-condition') {
      throw new SafeExpressionError(`Java member ${name} cannot be read from null`)
    }
    return undefined
  }
  if (name === 'length') {
    if (mode === 'java-condition' && !Array.isArray(target)) {
      throw new SafeExpressionError('Java .length field is supported only for arrays')
    }
    return readLength(target)
  }
  if (mode === 'java-condition') {
    throw new SafeExpressionError(
      `Java object field access cannot be simulated safely in the browser: ${name}`
    )
  }
  if (typeof target === 'object' && Object.prototype.hasOwnProperty.call(target, name)) {
    return (target as Record<string, unknown>)[name]
  }
  return undefined
}

function containsValue(container: unknown, item: unknown): boolean {
  if (Array.isArray(container)) {
    return container.some((entry) => looseEqual(entry, item))
  }
  return String(container ?? '').includes(String(item ?? ''))
}

function isEmpty(value: unknown): boolean {
  return value == null || value === '' || (Array.isArray(value) && value.length === 0)
}

function readLength(value: unknown): number {
  if (typeof value === 'string' || Array.isArray(value)) {
    return value.length
  }
  return 0
}

function parseInteger(value: unknown): number {
  const parsed = Number.parseInt(String(value ?? ''), 10)
  if (!Number.isFinite(parsed)) {
    throw new SafeExpressionError(`Value is not an integer: ${String(value)}`)
  }
  return parsed
}

function toBoolean(value: unknown): boolean {
  if (typeof value !== 'boolean') throw new SafeExpressionError('Logical operands must be boolean')
  return value
}

// Validate known result types in skipped branches without evaluating calls or dereferencing values.
function skippedCallValue(name: string): unknown {
  if (
    [
      'contains',
      'containsKey',
      'containsValue',
      'endsWith',
      'equals',
      'isEmpty',
      'isNotEmpty',
      'startsWith',
    ].includes(name)
  )
    return false
  if (['length', 'size', 'parseDouble', 'parseFloat', 'parseInt'].includes(name)) return 0
  if (['toLowerCase', 'toUpperCase'].includes(name)) return ''
  return UNEVALUATED
}

function validateSkippedJavaMethod(name: string, target: unknown, args: unknown[]): void {
  validateSkippedStringArgument(name, target, args[0])
  if (target === UNEVALUATED || target == null) return
  if (['startsWith', 'endsWith', 'toUpperCase', 'toLowerCase', 'length'].includes(name)) {
    requireStringTarget(name, target)
  }
  if (['containsKey', 'containsValue', 'get'].includes(name) && !isPlainObject(target)) {
    throw unsupportedTarget(name, target)
  }
  if (name === 'size' && !Array.isArray(target)) {
    throw unsupportedTarget(name, target)
  }
  if (name === 'contains' && typeof target !== 'string' && !Array.isArray(target)) {
    throw unsupportedTarget(name, target)
  }
  if (name === 'isEmpty') javaIsEmpty(target)
}

function validateSkippedStringArgument(name: string, target: unknown, argument: unknown): void {
  const stringMethod =
    ['startsWith', 'endsWith'].includes(name) || (name === 'contains' && typeof target === 'string')
  if (stringMethod && argument !== UNEVALUATED && argument !== null)
    requireStringArgument(name, argument)
}

function equalValues(left: unknown, right: unknown, operator: string): boolean {
  return operator === '===' || operator === '!==' ? Object.is(left, right) : looseEqual(left, right)
}

function toFiniteNumber(value: unknown, mode: EvaluationMode = 'script-preview'): number {
  if (mode === 'java-condition' && typeof value !== 'number') {
    throw new SafeExpressionError(`Java numeric operator received ${describeValue(value)}`)
  }
  const numberValue = typeof value === 'number' ? value : Number(String(value ?? '').trim())
  if (!Number.isFinite(numberValue)) {
    throw new SafeExpressionError(`Value is not numeric: ${String(value)}`)
  }
  if (
    mode === 'java-condition' &&
    Number.isInteger(numberValue) &&
    !Number.isSafeInteger(numberValue)
  ) {
    throw new SafeExpressionError('Java integer exceeds the browser safe-integer range')
  }
  return numberValue
}

function javaBooleanOperand(operand: ParsedValue): boolean | typeof UNEVALUATED {
  if (!operand.javaPrimitive && operand.javaReferenceKind !== 'boolean') {
    throw new SafeExpressionError(
      'Java boolean conditions require a primitive expression or a declared Boolean variable'
    )
  }
  if (operand.value === UNEVALUATED) return UNEVALUATED
  return toBoolean(operand.value)
}

function javaNumericOperand(operand: ParsedValue): number | typeof UNEVALUATED {
  const kind = operand.javaNumericKind
  if (!operand.javaPrimitive) {
    if (kind === 'float') {
      throw new SafeExpressionError(
        'Java Float precision and numeric promotion cannot be simulated safely in the browser'
      )
    }
    if (!kind) {
      throw new SafeExpressionError(
        'Java numeric comparisons require declared integral or Double variables; unknown references cannot be simulated'
      )
    }
  }
  // Validate the declaration before allowing a skipped nullable value.
  if (operand.value === UNEVALUATED) return UNEVALUATED
  const value = toFiniteNumber(operand.value, 'java-condition')
  if (kind && kind !== 'float' && kind !== 'double') {
    const [minimum, maximum] = JAVA_INTEGER_RANGES[kind]
    if (!Number.isInteger(value) || value < minimum || value > maximum) {
      throw new SafeExpressionError(`Browser value is outside the supported Java ${kind} range`)
    }
  }
  return value
}

function compareJavaNumbers(left: ParsedValue, right: ParsedValue, operator: string): boolean {
  const leftNumber = javaNumericOperand(left)
  const rightNumber = javaNumericOperand(right)
  if (leftNumber === UNEVALUATED || rightNumber === UNEVALUATED) return false
  if (operator === '>') return leftNumber > rightNumber
  if (operator === '>=') return leftNumber >= rightNumber
  if (operator === '<') return leftNumber < rightNumber
  return leftNumber <= rightNumber
}

function javaEqualityOperandType(operand: ParsedValue): 'number' | 'boolean' | undefined {
  if (typeof operand.value === 'number' || operand.javaNumericKind) return 'number'
  if (typeof operand.value === 'boolean' || operand.javaReferenceKind === 'boolean')
    return 'boolean'
}

function javaConditionEqual(left: ParsedValue, right: ParsedValue): boolean {
  if (left.value === null || right.value === null) {
    if (left.javaPrimitive || right.javaPrimitive) {
      throw new SafeExpressionError('Java primitives cannot be compared with null')
    }
    return left.value === right.value
  }
  if (!left.javaPrimitive && !right.javaPrimitive) {
    throw new SafeExpressionError(
      'Java reference equality cannot be recovered from browser values; use .equals(...) for values'
    )
  }
  const leftType = javaEqualityOperandType(left)
  const rightType = javaEqualityOperandType(right)
  if (leftType === 'number' || rightType === 'number') {
    const leftNumber = javaNumericOperand(left)
    const rightNumber = javaNumericOperand(right)
    if (leftNumber === UNEVALUATED || rightNumber === UNEVALUATED) return false
    return leftNumber === rightNumber
  }
  if (leftType === 'boolean' || rightType === 'boolean') {
    const leftBoolean = javaBooleanOperand(left)
    const rightBoolean = javaBooleanOperand(right)
    if (leftBoolean === UNEVALUATED || rightBoolean === UNEVALUATED) return false
    return leftBoolean === rightBoolean
  }
  throw new SafeExpressionError(
    'Java == and != are simulated only for numbers, booleans, and null; use .equals(...) for values'
  )
}

function javaObjectEquals(left: ParsedValue, right: ParsedValue): boolean {
  requireJavaReferenceValue(left)
  if (right.value === null) return false
  if (right.javaPrimitive) {
    return left.javaReferenceKind === 'boolean' && left.value === right.value
  }
  requireJavaReferenceValue(right)
  return left.javaReferenceKind === right.javaReferenceKind && left.value === right.value
}

function requireJavaReferenceValue(value: ParsedValue): void {
  const kind = value.javaReferenceKind
  if (
    (kind === 'string' && typeof value.value === 'string') ||
    (kind === 'character' && typeof value.value === 'string' && value.value.length === 1) ||
    (kind === 'boolean' && typeof value.value === 'boolean')
  ) {
    return
  }
  throw new SafeExpressionError('Declared Java reference type does not match the browser value')
}

function compareValues(left: unknown, right: unknown, operator: string): boolean {
  const leftNumber = asOptionalNumber(left)
  const rightNumber = asOptionalNumber(right)
  const leftComparable = leftNumber ?? String(left ?? '')
  const rightComparable = rightNumber ?? String(right ?? '')
  if (operator === '>') return leftComparable > rightComparable
  if (operator === '>=') return leftComparable >= rightComparable
  if (operator === '<') return leftComparable < rightComparable
  return leftComparable <= rightComparable
}

function asOptionalNumber(value: unknown): number | null {
  if (typeof value === 'number' && Number.isFinite(value)) {
    return value
  }
  if (typeof value === 'string' && value.trim() !== '') {
    const parsed = Number(value)
    return Number.isFinite(parsed) ? parsed : null
  }
  return null
}

function looseEqual(left: unknown, right: unknown): boolean {
  if (left == null || right == null) {
    return left == null && right == null
  }
  const leftNumber = asOptionalNumber(left)
  const rightNumber = asOptionalNumber(right)
  if (leftNumber !== null && rightNumber !== null) {
    return leftNumber === rightNumber
  }
  return Object.is(left, right)
}

function toDisplayValue(value: unknown, mode: EvaluationMode): string {
  if (mode === 'java-condition' && value === null) return 'null'
  return value == null ? '' : String(value)
}

function requireStringTarget(name: string, target: unknown): asserts target is string {
  if (typeof target !== 'string') throw unsupportedTarget(name, target)
}

function requireStringArgument(name: string, argument: unknown): asserts argument is string {
  if (typeof argument !== 'string') {
    throw new SafeExpressionError(`Java method ${name} requires a string argument`)
  }
}

function unsupportedTarget(name: string, target: unknown): SafeExpressionError {
  return new SafeExpressionError(
    `Java method ${name} is unsupported for browser value ${describeValue(target)}`
  )
}

function describeValue(value: unknown): string {
  if (value === null) return 'null'
  if (Array.isArray(value)) return 'array'
  return typeof value
}

function isPlainObject(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
}

function hasOwnMember(target: unknown, key: unknown): boolean {
  if (!isPlainObject(target) || typeof key !== 'string') {
    throw new SafeExpressionError('Map operation requires an object target and string key')
  }
  return Object.prototype.hasOwnProperty.call(target, key)
}

function objectValues(target: unknown): unknown[] {
  if (!isPlainObject(target)) {
    throw new SafeExpressionError('Map operation requires an object target')
  }
  return Object.values(target)
}

function readMapValue(target: unknown, key: unknown, missing: null | undefined): unknown {
  if (!isPlainObject(target) || typeof key !== 'string') {
    throw new SafeExpressionError('Map get requires an object target and string key')
  }
  return Object.prototype.hasOwnProperty.call(target, key) ? target[key] : missing
}
