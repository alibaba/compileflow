import type { ProcessNode } from './flowDefinition'
import { isBpmnNode } from './typeGuards'

export type VisibleVariableTypes = ReadonlyMap<string, string | undefined>

type VariableDeclaration = { type?: string; dataType?: string }

/** The action executes inside its enclosing iterations and its own BPMN multi-instance iteration. */
export function visibleActionVariableTypes(
  node: ProcessNode,
  nodes: ReadonlyMap<string, ProcessNode>,
  processVariables: ReadonlyMap<string, VariableDeclaration>
): VisibleVariableTypes {
  const visible = new Map(
    [...processVariables].map(([name, variable]) => [name, variable.type ?? variable.dataType])
  )
  const scopes: ProcessNode[] = [node]
  const visited = new Set([node.id])
  let parentId = node.parentId
  while (parentId && !visited.has(parentId)) {
    visited.add(parentId)
    const parent = nodes.get(parentId)
    if (!parent) break
    scopes.push(parent)
    parentId = parent.parentId
  }
  scopes.reverse().forEach((scope) => addIterationVariables(visible, scope))
  return visible
}

function addIterationVariables(visible: Map<string, string | undefined>, node: ProcessNode) {
  if (isBpmnNode(node)) {
    const loop = node.properties.loopCharacteristics
    if (loop?.type === 'multiInstance') {
      if (loop.item) visible.set(loop.item, loop.itemType)
      if (loop.index) visible.set(loop.index, 'int')
    }
    return
  }
  if (node.type === 'foreach' && node.properties.item) {
    visible.set(node.properties.item, node.properties.itemType)
  }
  if ((node.type === 'foreach' || node.type === 'while') && node.properties.index) {
    visible.set(node.properties.index, 'int')
  }
}
