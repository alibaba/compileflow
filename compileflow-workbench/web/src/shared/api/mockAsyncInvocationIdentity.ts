import type { AsyncInvocationRequest } from '@/shared/contracts'

import { executionJsonBody, requireObjectJson } from './executionJson'

type MockRequest = Omit<AsyncInvocationRequest, 'params'> & { invocationId: string }
type IdentityValue = string | IdentityValue[]

/** Mock admission uses the Server's persisted value identity without rounding business numbers. */
export function prepareMockAsyncInvocation(
  code: string,
  request: MockRequest,
  paramsJson: string
): { request: MockRequest; identity: string } {
  requireMockProcessCode(code)
  requireIdentifier(request.invocationId, 'invocationId', 128, true)
  const { version, alias, routingKey, attributes } = normalizeRoute(
    request.routing,
    request.invocationId
  )
  const maxAttempts = request.maxAttempts ?? 1
  const retryDelayMs = request.retryDelayMs ?? 1000
  if (!Number.isInteger(maxAttempts) || maxAttempts < 1 || maxAttempts > 100) {
    throw new Error('maxAttempts must be between 1 and 100')
  }
  if (!Number.isInteger(retryDelayMs) || retryDelayMs < 0 || retryDelayMs > 604800000) {
    throw new Error('retryDelayMs must be between 0 and 604800000')
  }
  const routing = version ? { version } : { alias: alias!, routingKey, attributes }
  const normalized = { ...request, routing, maxAttempts, retryDelayMs }
  const identity = canonicalIdentity(
    executionJsonBody(
      {
        invocationId: request.invocationId,
        processCode: code,
        routing: version
          ? { version }
          : { alias, routingKey: routingKey ?? request.invocationId, attributes },
        maxAttempts,
        retryDelayMs,
      },
      'params',
      paramsJson
    )
  )
  return { request: normalized, identity }
}

export function requireMockProcessCode(code: string): void {
  requireIdentifier(code, 'processCode', 128)
}

function normalizeRoute(routing: MockRequest['routing'], invocationId: string) {
  const version = routeText(routing.version, 'version')
  const alias = routeText(routing.alias, 'alias')
  const routingKey = routing.routingKey || undefined
  const attributes = routing.attributes ?? {}
  if ((version === undefined) === (alias === undefined)) {
    throw new Error('routing must contain exactly one of version or alias')
  }
  if (version && (routingKey !== undefined || Object.keys(attributes).length > 0)) {
    throw new Error('routingKey and attributes require an alias route')
  }
  if (alias) validateAliasOptions(routingKey ?? invocationId, attributes)
  return { version, alias, routingKey, attributes }
}

// These checks mirror ProcessIdentifiers and AliasRoutingOptions at mock admission.
// They are not an alternative to the Server's authoritative validation.
function requireIdentifier(value: string, name: string, maximum: number, invocation = false) {
  const invalidCharacter = invocation ? /[^A-Za-z0-9._:@-]/ : /[^A-Za-z0-9._-]/
  if (!/^[A-Za-z0-9]/.test(value) || invalidCharacter.test(value) || value.length > maximum) {
    throw new Error(name + ' is invalid')
  }
}

function routeText(value: string | null | undefined, name: string): string | undefined {
  if (value == null) return undefined
  requireRoutingText(value, name)
  let start = 0
  let end = value.length
  // Match the Server's ASCII trimming without rewriting opaque routing keys.
  while (start < end && value.charCodeAt(start) <= 32) start++
  while (end > start && value.charCodeAt(end - 1) <= 32) end--
  const normalized = value.slice(start, end) || undefined
  if (normalized !== undefined) requireIdentifier(normalized, name, 64)
  return normalized
}

function requireRoutingText(value: string, name: string, maximum?: number) {
  let characters = 0
  for (const character of value) {
    const point = character.codePointAt(0)!
    if (point === 0 || (point >= 0xd800 && point <= 0xdfff)) {
      throw new Error(name + ' must be valid NUL-free Unicode')
    }
    characters++
  }
  if (maximum !== undefined && characters > maximum) {
    throw new Error(name + ' exceeds its character limit')
  }
}

const reservedAttributeNames = new Set([
  'alias',
  'version',
  'namespace',
  'processCode',
  'routingKey',
])

function validateAliasOptions(routingKey: string, attributes: Record<string, string>) {
  requireRoutingText(routingKey, 'routingKey', 512)
  const entries = Object.entries(attributes)
  if (entries.length > 32) throw new Error('Too many alias routing attributes')
  const encoder = new TextEncoder()
  let bytes = encoder.encode(routingKey).length
  for (const [name, value] of entries) {
    requireRoutingText(name, 'Alias routing attribute name', 128)
    requireRoutingText(value, 'Alias routing attribute value', 2048)
    if (
      name.length === 0 ||
      /^\p{White_Space}|\p{White_Space}$/u.test(name) ||
      /[\p{Cc}\p{Cf}]/u.test(name) ||
      reservedAttributeNames.has(name) ||
      name.startsWith('__cf_')
    ) {
      throw new Error('Invalid or reserved alias routing attribute name')
    }
    bytes += encoder.encode(name).length + encoder.encode(value).length
    if (bytes > 32 * 1024) throw new Error('Alias routing inputs exceed their UTF-8 byte limit')
  }
}

function canonicalIdentity(source: string): string {
  if (source.length > 4 * 1024 * 1024) throw new Error('Async invocation payload is too large')
  requireObjectJson(source)
  // Syntax is validated above. Read numeric tokens directly; parsed JS numbers would lose scale,
  // large integers, tiny nonzero values and signed zero. Tags keep JSON types unambiguous.
  const tokens = source.match(
    /"(?:\\.|[^"\\])*"|-?(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][+-]?\d+)?|true|false|null|[{}[\]:,]/g
  )!
  let index = 0

  function take(expected: string): void {
    if (tokens[index++] !== expected) throw new Error('Invalid async invocation JSON')
  }

  function string(token: string): string {
    const value = JSON.parse(token) as string
    for (const character of value) {
      const point = character.codePointAt(0)!
      if (point >= 0xd800 && point <= 0xdfff) {
        throw new Error('Async invocation request must be valid Unicode')
      }
    }
    return value
  }

  function value(depth: number): IdentityValue {
    const token = tokens[index++]
    if (token === '{' || token === '[') {
      if (depth > 64) throw new Error('Async invocation JSON is nested too deeply')
    }
    if (token === '{') {
      const entries: [string, IdentityValue][] = []
      const names = new Set<string>()
      while (tokens[index] !== '}') {
        if (entries.length > 0) take(',')
        const name = string(tokens[index++])
        if (names.has(name)) throw new Error('Duplicate JSON properties are not allowed')
        names.add(name)
        take(':')
        entries.push([name, value(depth + 1)])
      }
      take('}')
      entries.sort(([left], [right]) => (left < right ? -1 : left > right ? 1 : 0))
      return ['object', entries]
    }
    if (token === '[') {
      const children: IdentityValue[] = []
      while (tokens[index] !== ']') {
        if (children.length > 0) take(',')
        children.push(value(depth + 1))
      }
      take(']')
      return ['array', children]
    }
    if (token.startsWith('"')) return ['string', string(token)]
    if (token === 'true' || token === 'false' || token === 'null') return [token]
    return numberIdentity(token)
  }

  const identity = value(1)
  if (index !== tokens.length) throw new Error('Invalid async invocation JSON')
  return JSON.stringify(identity)
}

function numberIdentity(token: string): IdentityValue {
  if (token.length > 1000) throw new Error('Async invocation JSON number is too long')
  const [mantissa, exponentText = '0'] = token.toLowerCase().split('e')
  const exponent = BigInt(exponentText)
  const decimalPoint = mantissa.indexOf('.')
  const fractionDigits = decimalPoint < 0 ? 0 : mantissa.length - decimalPoint - 1
  const scale = BigInt(fractionDigits) - exponent
  if (
    exponent < -2147483647n ||
    exponent > 2147483647n ||
    scale < -2147483648n ||
    scale > 2147483647n
  ) {
    throw new Error('Async invocation JSON number scale is out of range')
  }
  const coefficient = BigInt(mantissa.replace('.', ''))
  const exact = coefficient === 0n && token.startsWith('-') ? '-0' : coefficient.toString()
  return ['number', exact, scale.toString()]
}
