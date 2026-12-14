import type { ActionDefinition, InputMapping, OutputMapping } from '@/shared/processes/types/action'
import type { ProcessVariable } from '@/shared/processes/types/flowDefinition'
import { requireGeneratedJavaIdentifier } from '@/shared/processes/types/javaIdentifiers'

import {
  JAVA_INTEGER_RANGES,
  JAVA_NUMERIC_KINDS,
  MAX_EXPRESSION_LENGTH,
  SafeExpressionError,
  tokenizeScalarExpression,
} from './safeExpressionEvaluator'
import {
  SIM_ERROR_SCRIPT_EXPRESSION,
  SIM_ERROR_SCRIPT_INPUT,
  SIM_ERROR_SCRIPT_OUTPUT,
  SIM_ERROR_SCRIPT_UNSUPPORTED,
  SIM_ERROR_VARIABLE_DEFAULT,
  SIM_ERROR_VARIABLE_INPUT,
  SIM_ERROR_VARIABLE_TYPE,
} from './simulationErrors'

type Kind = 'int' | 'long' | 'double' | 'boolean' | 'string' | 'null'
type Scalar = { kind: Kind; value: number | boolean | string | null }
type Language = 'java' | 'qlexpress'
type Scope = (name: string) => Scalar

function unsupported(): never {
  throw new SafeExpressionError('Outside the scalar script preview subset')
}

function kindOf(type: string | undefined): Kind {
  switch (type) {
    case 'String':
    case 'java.lang.String':
      return 'string'
    case 'boolean':
    case 'Boolean':
    case 'java.lang.Boolean':
      return 'boolean'
    case 'int':
    case 'Integer':
    case 'java.lang.Integer':
      return 'int'
    case 'long':
    case 'Long':
    case 'java.lang.Long':
      return 'long'
    case 'double':
    case 'Double':
    case 'java.lang.Double':
      return 'double'
    default:
      return unsupported()
  }
}

function scalar(kind: Kind, value: unknown): Scalar {
  if (value === null) return { kind, value }
  if (kind === 'boolean' && typeof value === 'boolean') return { kind, value }
  if (kind === 'string' && typeof value === 'string') return { kind, value }
  if (typeof value !== 'number' || !Number.isFinite(value)) return unsupported()
  return numericScalar(kind, value)
}

function numericScalar(kind: Kind, value: number): Scalar {
  if (Number.isInteger(value) && !Number.isSafeInteger(value)) return unsupported()
  if (kind === 'double') return { kind, value }
  if (!Number.isSafeInteger(value)) return unsupported()
  if (kind !== 'int' && kind !== 'long') return unsupported()
  const [min, max] = JAVA_INTEGER_RANGES[kind]
  if (value < min || value > max) return unsupported()
  return { kind, value }
}

function literal(type: string | undefined, text: string): Scalar {
  const kind = kindOf(type)
  if (kind === 'string') return { kind, value: text }
  // Match the engine's Java String.trim for XML whitespace. NBSP and BOM are data.
  const raw = text.replace(/^[ \t\n\f\r\v]+|[ \t\n\f\r\v]+$/g, '')
  if (kind === 'boolean') {
    if (!/^(true|false)$/i.test(raw)) return unsupported()
    return { kind, value: raw.toLowerCase() === 'true' }
  }
  if (
    kind === 'double'
      ? !/^[+-]?(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?$/.test(raw)
      : !/^[+-]?\d+$/.test(raw)
  ) {
    return unsupported()
  }
  return scalar(kind, Number(raw))
}

// String.isBlank includes Unicode spaces except the non-breaking spaces.
function isJavaBlank(text: string): boolean {
  return /^[ \t\n\f\r\v\u1680\u2000-\u2006\u2008-\u200A\u2028\u2029\u205F\u3000]*$/.test(text)
}

function narrowInteger(kind: 'byte' | 'short', value: unknown): number {
  const [min, max] = JAVA_INTEGER_RANGES[kind]
  const n = typeof value === 'string' ? literal('int', value).value : value
  if (typeof n !== 'number' || !Number.isInteger(n) || n < min || n > max) return unsupported()
  return n
}

function parameterValue(type: string, value: unknown): unknown {
  if (type === 'Object' || type === 'java.lang.Object') return value
  const raw = type.split('<', 1)[0]
  if (['java.util.List', 'java.util.ArrayList'].includes(raw))
    return value === null || Array.isArray(value) ? value : unsupported()
  if (['java.util.Map', 'java.util.HashMap', 'java.util.LinkedHashMap'].includes(raw))
    return typeof value === 'object' && !Array.isArray(value) ? value : unsupported()
  if (['Character', 'char', 'java.lang.Character'].includes(type))
    return value === null || (typeof value === 'string' && value.length === 1)
      ? value
      : unsupported()
  return scalarParameter(type, value)
}

function scalarParameter(type: string, value: unknown): unknown {
  const numeric = JAVA_NUMERIC_KINDS.get(type)
  if (numeric === 'byte' || numeric === 'short') {
    if (value === null) return null
    return narrowInteger(numeric, value)
  }
  if (numeric === 'float') {
    if (value === null) return null
    return typeof value === 'number' && Number.isFinite(Math.fround(value))
      ? Math.fround(value)
      : unsupported()
  }

  const kind = kindOf(type)
  if (typeof value === 'string') return literal(type, value).value
  if (kind === 'string' && (typeof value === 'boolean' || Number.isSafeInteger(value)))
    return String(value)
  return scalar(kind, value).value
}

export function prepareSimulationVariables(
  declarations: readonly ProcessVariable[],
  inputs: Record<string, unknown>
): Map<string, unknown> {
  const parameters = new Map(
    declarations.filter((v) => v.inOutType === 'param').map((v) => [v.name, v.type])
  )
  const variables = new Map<string, unknown>()
  for (const [name, value] of Object.entries(structuredClone(inputs))) {
    const type = parameters.get(name)
    if (!type) throw new Error(`${SIM_ERROR_VARIABLE_INPUT}:${name}`)
    try {
      variables.set(name, parameterValue(type, value))
    } catch (cause) {
      throw new Error(`${SIM_ERROR_VARIABLE_TYPE}:${name}`, { cause })
    }
  }
  applySimulationDefaults(declarations, variables)
  return variables
}

export function applySimulationDefaults(
  declarations: readonly ProcessVariable[],
  variables: Map<string, unknown>
): void {
  const defaults = new Map<string, unknown>()
  for (const { name, type, defaultValue } of declarations) {
    try {
      const absent =
        defaultValue === undefined ||
        (isJavaBlank(defaultValue) &&
          !['String', 'java.lang.String', 'char', 'Character', 'java.lang.Character'].includes(
            type
          ))
      defaults.set(name, absent ? null : literal(type, defaultValue).value)
    } catch (cause) {
      throw new Error(`${SIM_ERROR_VARIABLE_DEFAULT}:${name}`, { cause })
    }
  }
  for (const [name, value] of defaults) {
    if (!variables.has(name)) variables.set(name, value)
  }
}

function checkedBinding(type: string | undefined, result: Scalar): Scalar {
  const kind = kindOf(type)
  if (
    result.value === null &&
    (type === 'int' || type === 'boolean' || type === 'long' || type === 'double')
  )
    return unsupported()
  if (result.kind === kind || result.kind === 'null') return { kind, value: result.value }
  // Only primitive destinations permit unboxing followed by widening.
  if (type === 'long' && result.kind === 'int') return scalar('long', result.value)
  if (type === 'double' && (result.kind === 'int' || result.kind === 'long'))
    return scalar('double', result.value)
  return unsupported()
}

function numericKind(left: Kind, right: Kind): Kind {
  if (left === 'double' || right === 'double') return 'double'
  if (left === 'long' || right === 'long') return 'long'
  return 'int'
}

function calculate(left: Scalar, op: string, right: Scalar, language: Language): Scalar {
  if (op === '+' && (left.kind === 'string' || right.kind === 'string')) {
    // QLExpress resolves '+' from runtime values. A null String does not force concatenation.
    if (
      language === 'qlexpress' &&
      typeof left.value !== 'string' &&
      typeof right.value !== 'string'
    )
      return unsupported()
    // Java and JavaScript format floating-point values differently.
    if (left.kind === 'double' || right.kind === 'double') return unsupported()
    return scalar('string', String(left.value) + String(right.value))
  }
  const a = left.value
  const b = right.value
  if (typeof a !== 'number' || typeof b !== 'number') return unsupported()
  const kind = numericKind(left.kind, right.kind)
  // QLExpress has provider-specific decimal and division behavior.
  if (language === 'qlexpress' && (kind !== 'int' || op === '/' || op === '%')) return unsupported()
  return numericResult(kind, a, op, b)
}

function numericResult(kind: Kind, a: number, op: string, b: number): Scalar {
  switch (op) {
    case '+':
      return scalar(kind, a + b)
    case '-':
      return scalar(kind, a - b)
    case '*':
      return scalar(kind, a * b)
    case '/':
      return scalar(kind, kind === 'double' ? a / b : Math.trunc(a / b))
    case '%':
      return scalar(kind, a % b)
    default:
      return unsupported()
  }
}

function reference(name: string, lookup: Scope): Scalar {
  if (name === 'null') return scalar('null', null)
  if (name === 'true' || name === 'false') return scalar('boolean', name === 'true')
  return lookup(name)
}

// Read-only grammar. No assignments, provider calls, implicit process variables,
// JavaScript coercion, or access to arbitrary object members.
function expression(text: string, language: Language, lookup: Scope): Scalar {
  const tokens = tokenizeScalarExpression(text)
  let index = 0
  function atom(): Scalar {
    const token = tokens[index++]
    if (token.type === 'string') return scalar('string', token.value)
    if (token.type === 'identifier') return reference(token.value, lookup)
    if (token.type === 'punctuation' && token.value === '(') {
      const value = read(0)
      const end = tokens[index++]
      if (end.type !== 'punctuation' || end.value !== ')') return unsupported()
      return value
    }
    const negative = token.type === 'operator' && token.value === '-'
    const number = negative ? tokens[index++] : token
    if (number.type !== 'number') return unsupported()
    const kind = number.value.includes('.') ? 'double' : 'int'
    if (language === 'qlexpress' && (negative || kind === 'double')) return unsupported()
    return scalar(kind, (negative ? -1 : 1) * Number(number.value))
  }
  function read(min: number): Scalar {
    let result = atom()
    while (tokens[index].type === 'operator') {
      const op = tokens[index].value
      if (!['+', '-', '*', '/', '%'].includes(op)) return unsupported()
      const precedence = op === '+' || op === '-' ? 1 : 2
      if (precedence < min) break
      index++
      result = calculate(result, op, read(precedence + 1), language)
    }
    return result
  }
  const result = read(0)
  if (tokens[index].type !== 'eof') return unsupported()
  return result
}

function scriptResult(
  source: string,
  language: Language,
  bindings: ReadonlyMap<string, Scalar>
): Scalar {
  if (source.length > MAX_EXPRESSION_LENGTH) return unsupported()
  const body = source.replace(/^[ \t\f\r\n]+|[ \t\f\r\n]+$/g, '')
  const text =
    language === 'java'
      ? /^return(?![A-Za-z0-9_$])([\s\S]*);$/.exec(body)?.[1]
      : body.replace(/;$/, '')
  if (!text) return unsupported()
  return expression(text, language, (name) => bindings.get(name) ?? unsupported())
}

function inputValue(mapping: InputMapping, root: Scope): Scalar {
  if (mapping.metadata !== undefined) return unsupported()
  if (mapping.value !== undefined)
    return mapping.source === undefined ? literal(mapping.dataType, mapping.value) : unsupported()
  if (mapping.source === undefined) return unsupported()
  return checkedBinding(mapping.dataType, expression(mapping.source, 'java', root))
}

function outputValue(
  mapping: OutputMapping,
  processType: string | undefined,
  result: Scalar
): Scalar['value'] {
  if (
    mapping.source !== undefined ||
    ('value' in mapping && mapping.value !== undefined) ||
    ('metadata' in mapping && mapping.metadata !== undefined)
  )
    return unsupported()
  const output = checkedBinding(mapping.dataType, result)
  const target = kindOf(processType)
  if (target === output.kind || output.value === null) return output.value
  if (target === 'string' && output.kind !== 'double') return String(output.value)
  return unsupported()
}

function isSupported(
  action: ActionDefinition | undefined
): action is ActionDefinition & { language: Language } {
  return (
    !!action &&
    action.actionType === 'script' &&
    (action.language === 'java' || action.language === 'qlexpress') &&
    (action.execution === undefined || action.execution === 'replayable') &&
    action.effectPolicy === undefined &&
    action.invocationPolicy === undefined &&
    action.className === undefined &&
    action.bean === undefined &&
    action.method === undefined
  )
}

/** Produce at most one pending write. Callers commit only after every check succeeds. */
export function previewScript(
  nodeId: string,
  action: ActionDefinition | undefined,
  declarations: readonly ProcessVariable[],
  variables: ReadonlyMap<string, unknown>
): { target: string; value: Scalar['value'] } | undefined {
  if (!isSupported(action)) {
    throw new Error(`${SIM_ERROR_SCRIPT_UNSUPPORTED}:${nodeId}`)
  }
  const types = new Map(declarations.map(({ name, type }) => [name, type]))
  const root: Scope = (name) => scalar(kindOf(types.get(name)), variables.get(name))
  const bindings = new Map<string, Scalar>()
  let output: OutputMapping | undefined
  let failure = SIM_ERROR_SCRIPT_INPUT
  try {
    for (const mapping of action.mappings ?? []) {
      failure = mapping.direction === 'input' ? SIM_ERROR_SCRIPT_INPUT : SIM_ERROR_SCRIPT_OUTPUT
      requireGeneratedJavaIdentifier(mapping.target, 'target')
      if (mapping.direction === 'output') {
        if (output) return unsupported()
        output = mapping
      } else {
        if (mapping.direction !== 'input' || bindings.has(mapping.target)) return unsupported()
        bindings.set(mapping.target, inputValue(mapping, root))
      }
    }
    failure = SIM_ERROR_SCRIPT_EXPRESSION
    const result = scriptResult(action.source ?? '', action.language, bindings)
    if (!output) return undefined
    failure = SIM_ERROR_SCRIPT_OUTPUT
    return { target: output.target, value: outputValue(output, types.get(output.target), result) }
  } catch (cause) {
    throw new Error(`${failure}:${nodeId}`, { cause })
  }
}
