import type { Location } from 'react-router-dom'

import { isSiteWorkbench } from '@/shared/config/siteEntry'

// A link from the public website cannot carry the router state used inside Workbench.
function siteExampleSelection(search: string) {
  if (!isSiteWorkbench()) return
  const query = new URLSearchParams(search)
  const exampleId = query.get('exampleId')
  const nodeId = query.get('nodeId')
  if (
    query.get('source') !== 'example' ||
    !exampleId ||
    !nodeId ||
    !/^[a-zA-Z_][\w.:-]{0,127}$/.test(nodeId) ||
    ['source', 'exampleId', 'modelType', 'nodeId'].some((key) => query.getAll(key).length !== 1)
  )
    return
  return { exampleId, nodeId }
}

export function requestedExampleNode(
  exampleId: string,
  { state, search }: Pick<Location<unknown>, 'state' | 'search'>
) {
  const origin =
    (state as { exampleId?: unknown; nodeId?: unknown } | null) ?? siteExampleSelection(search)
  if (origin?.exampleId === exampleId && typeof origin.nodeId === 'string') return origin.nodeId
}
