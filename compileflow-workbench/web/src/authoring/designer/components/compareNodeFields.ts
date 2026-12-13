import type { ProcessNode } from '@/shared/processes/types/flowDefinition'

type Path = (string | number)[]

function fields(node: ProcessNode) {
  const values = new Map<string, { path: Path; value: unknown }>()
  function add(path: Path, value: unknown) {
    if (value === undefined) return
    if (value !== null && typeof value === 'object') {
      const entries = Object.entries(value).filter(([, entry]) => entry !== undefined)
      if (entries.length) {
        for (const [key, entry] of entries)
          add([...path, Array.isArray(value) ? Number(key) : key], entry)
        return
      }
    }
    values.set(JSON.stringify(path), { path, value })
  }
  add(['type'], node.type)
  add(['documentation'], node.documentation)
  for (const [key, value] of Object.entries(node.properties)) add(['properties', key], value)
  return values
}

// Compare the declarations as edited. Mapping order is meaningful, object key
// order is not. Layout and the edges (incl. branch conditions) are separate data.
export function compareNodeFields(node: ProcessNode, other: ProcessNode) {
  const left = fields(node)
  const right = fields(other)
  return [...new Set([...left.keys(), ...right.keys()])].map((key) => {
    const a = left.get(key)
    const b = right.get(key)
    const path = (a ?? b)!.path
    return {
      key,
      field: path
        .slice(path[0] === 'properties' ? 1 : 0)
        .map((entry, index) =>
          typeof entry === 'number' ? '[' + entry + ']' : (index ? '.' : '') + entry
        )
        .join(''),
      left: a?.value,
      right: b?.value,
      different: JSON.stringify(a?.value) !== JSON.stringify(b?.value),
    }
  })
}
