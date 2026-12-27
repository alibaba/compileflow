import type {
  BaseConnection,
  BaseNode,
  UnifiedProcessDefinition,
} from '@/shared/processes/types/flowDefinition'

import { indexConnections, isTerminalScopeExit } from './connectionIndex'
import { collectReachableNodes, findDirectedCycles } from './directedGraph'

export enum ValidationLevel {
  ERROR = 'error', // 错误 - 必须修复
  WARNING = 'warning', // 警告 - 建议修复
  INFO = 'info', // 信息 - 提示优化
}

type ValidationIssueType =
  | 'cycle'
  | 'isolated'
  | 'deadlock'
  | 'unreachable'
  | 'multi-start'
  | 'multi-end'
  | 'no-end'
  | 'orphan-edge'
  | 'property'

interface ValidationIssueBase {
  /** 问题级别 */
  level: ValidationLevel

  /** Interpolation values for i18n message templates. */
  params?: Record<string, string | number>

  /** 涉及的节点ID列表 */
  nodeIds: string[]

  /** 涉及的连接线ID列表 */
  connectionIds?: string[]
}

export type ValidationIssue =
  | (ValidationIssueBase & { type: 'property'; code: string })
  | (ValidationIssueBase & {
      type: Exclude<ValidationIssueType, 'property'>
      code?: never
    })

export interface TopologyValidationResult {
  /** 是否通过验证 */
  valid: boolean

  /** 问题列表 */
  issues: ValidationIssue[]

  /** 错误数量 */
  errorCount: number

  /** 警告数量 */
  warningCount: number

  /** 信息数量 */
  infoCount: number
}

interface GraphNode {
  id: string
  inDegree: number
  outDegree: number
  neighbors: string[]
  reverseNeighbors: string[]
}

class ProcessTopologyValidator {
  private flowDef: UnifiedProcessDefinition
  private nodeMap: Map<string, BaseNode>
  private graph: Map<string, GraphNode>
  private issues: ValidationIssue[]
  private connectionIndex = indexConnections<BaseConnection>([])

  constructor(flowDef: UnifiedProcessDefinition) {
    this.flowDef = flowDef
    this.connectionIndex = indexConnections(flowDef.connections)
    this.nodeMap = new Map()
    this.graph = new Map()
    this.issues = []
    this.buildGraph()
  }

  validate(): TopologyValidationResult {
    this.issues = []

    this.detectMultipleStartPoints()
    this.detectNoEndPoint()
    this.detectCycles()
    this.detectIsolatedNodes()
    this.detectUnreachableNodes()
    this.detectDeadlocks()

    const errorCount = this.issues.filter((i) => i.level === ValidationLevel.ERROR).length
    const warningCount = this.issues.filter((i) => i.level === ValidationLevel.WARNING).length
    const infoCount = this.issues.filter((i) => i.level === ValidationLevel.INFO).length

    return {
      valid: errorCount === 0,
      issues: this.issues,
      errorCount,
      warningCount,
      infoCount,
    }
  }

  private buildGraph() {
    // 构建节点映射
    this.flowDef.nodes.forEach((node) => {
      if (node.type === 'note') return
      this.nodeMap.set(node.id, node)
      this.graph.set(node.id, {
        id: node.id,
        inDegree: 0,
        outDegree: 0,
        neighbors: [],
        reverseNeighbors: [],
      })
    })

    // 构建邻接表
    this.flowDef.connections.forEach((conn) => {
      const sourceNode = this.graph.get(conn.sourceId)
      const targetNode = this.graph.get(conn.targetId)

      if (sourceNode && targetNode) {
        sourceNode.neighbors.push(conn.targetId)
        sourceNode.outDegree++
        targetNode.reverseNeighbors.push(conn.sourceId)
        targetNode.inDegree++
      }
    })
    this.addAbruptScopeExits()
  }

  private addAbruptScopeExits(): void {
    if (this.flowDef.type !== 'TBBPM') return
    const ends = this.endNodes()
    if (ends.length !== 1 || !ends[0].parentId) return
    const end = ends[0]
    const endGraph = this.graph.get(end.id)!
    // Match semantic reachability without adding transitions to the authored graph.
    this.graph.forEach((graphNode, nodeId) => {
      const node = this.nodeMap.get(nodeId)!
      if (node.parentId !== end.parentId || !isTerminalScopeExit(node, graphNode.outDegree)) {
        return
      }
      graphNode.neighbors.push(end.id)
      graphNode.outDegree++
      endGraph.reverseNeighbors.push(nodeId)
      endGraph.inDegree++
    })
  }

  private detectMultipleStartPoints() {
    const startNodes = this.startNodes()

    if (startNodes.length === 0) {
      this.issues.push({
        level: ValidationLevel.ERROR,
        type: 'multi-start',
        nodeIds: [],
      })
    } else if (startNodes.length > 1) {
      this.issues.push({
        level: ValidationLevel.ERROR,
        type: 'multi-start',
        nodeIds: startNodes.map((n) => n.id),
      })
    }
  }

  private detectNoEndPoint() {
    const endNodes = this.endNodes()

    if (endNodes.length === 0) {
      this.issues.push({
        level: ValidationLevel.ERROR,
        type: 'no-end',
        nodeIds: [],
      })
    } else if (endNodes.length > 1) {
      this.issues.push({
        level: ValidationLevel.ERROR,
        type: 'multi-end',
        params: { count: endNodes.length },
        nodeIds: endNodes.map((node) => node.id),
      })
    }
  }

  private detectCycles() {
    const cycles = findDirectedCycles(
      this.graph.keys(),
      (nodeId) => this.graph.get(nodeId)?.neighbors ?? []
    )
    cycles.forEach((cycle, index) => {
      this.issues.push({
        level: ValidationLevel.ERROR,
        type: 'cycle',
        params: {
          index: index + 1,
          path: cycle.map((id) => this.getNodeName(id)).join(' → '),
        },
        nodeIds: cycle,
      })
    })
  }

  private detectIsolatedNodes() {
    const isolatedNodes: string[] = []

    this.graph.forEach((graphNode, nodeId) => {
      if (graphNode.inDegree === 0 && graphNode.outDegree === 0) {
        const node = this.nodeMap.get(nodeId)
        // Start和End节点允许单向连接
        if (
          node &&
          node.type !== 'start' &&
          node.type !== 'bpmn:StartEvent' &&
          node.type !== 'end' &&
          node.type !== 'bpmn:EndEvent'
        ) {
          isolatedNodes.push(nodeId)
        }
      }
    })

    if (isolatedNodes.length > 0) {
      this.issues.push({
        level: ValidationLevel.WARNING,
        type: 'isolated',
        params: { count: isolatedNodes.length },
        nodeIds: isolatedNodes,
      })
    }
  }

  private detectUnreachableNodes() {
    const startNodes = this.startNodes()

    if (startNodes.length === 0) return // 没有起点，跳过

    const reachable = collectReachableNodes(
      startNodes.map((node) => node.id),
      (nodeId) => this.graph.get(nodeId)?.neighbors ?? []
    )

    // 找出不可达节点
    const unreachableNodes: string[] = []
    this.graph.forEach((_, nodeId) => {
      if (!reachable.has(nodeId)) {
        unreachableNodes.push(nodeId)
      }
    })

    if (unreachableNodes.length > 0) {
      this.issues.push({
        level: ValidationLevel.ERROR,
        type: 'unreachable',
        params: { count: unreachableNodes.length },
        nodeIds: unreachableNodes,
      })
    }
  }

  private detectDeadlocks() {
    const concurrentGateways = this.flowDef.nodes.filter(
      (node) =>
        node.type === 'parallel' ||
        node.type === 'inclusive' ||
        node.type === 'bpmn:ParallelGateway' ||
        node.type === 'bpmn:InclusiveGateway'
    )

    concurrentGateways.forEach((gateway) => {
      const graphNode = this.graph.get(gateway.id)
      if (!graphNode) return
      const incomingCount = graphNode.inDegree

      // Fork Gateway（分支）: outDegree > 1, inDegree = 1
      const isFork = graphNode.outDegree > 1 && incomingCount === 1

      // Join Gateway（合并）: inDegree > 1, outDegree = 1
      const isJoin = incomingCount > 1 && graphNode.outDegree === 1

      if (!isFork && !isJoin) {
        this.issues.push({
          level: ValidationLevel.ERROR,
          type: 'deadlock',
          params: {
            name: this.getNodeName(gateway.id),
            inDegree: incomingCount,
            outDegree: graphNode.outDegree,
          },
          nodeIds: [gateway.id],
        })
      }

      if (isFork) {
        const convergence = this.findMatchingConvergence(gateway.id, gateway.type)
        this.warnRepeatedBranchTargets(gateway, convergence)
        if (!convergence) {
          this.issues.push({
            level: ValidationLevel.ERROR,
            type: 'deadlock',
            params: {
              variant: 'missingJoin',
              name: this.getNodeName(gateway.id),
            },
            nodeIds: [gateway.id],
          })
        } else if (
          gateway.type === 'bpmn:ParallelGateway' &&
          this.nodeMap.get(convergence)?.type === 'bpmn:ParallelGateway'
        ) {
          this.validateBpmnParallelJoin(gateway.id, convergence)
        }
      }
    })
  }

  private warnRepeatedBranchTargets(
    gateway: UnifiedProcessDefinition['nodes'][number],
    convergence: string | undefined
  ) {
    const byTarget = new Map<string, string[]>()
    for (const edge of this.connectionIndex.outgoing.get(gateway.id) ?? []) {
      // A default branch cannot run together with any conditional branch.
      if (gateway.type === 'inclusive' && edge.condition === undefined) continue
      if (gateway.type === 'bpmn:InclusiveGateway' && gateway.properties.default === edge.id)
        continue
      const target = this.nodeMap.get(edge.targetId)
      if (
        !target ||
        target.id === convergence ||
        target.type === 'end' ||
        target.type === 'bpmn:EndEvent'
      )
        continue
      const ids = byTarget.get(target.id)
      if (ids) ids.push(edge.id)
      else byTarget.set(target.id, [edge.id])
    }
    for (const [target, ids] of byTarget) {
      if (ids.length < 2) continue
      this.issues.push({
        level: ValidationLevel.WARNING,
        type: 'property',
        code: 'gateway.repeatedBranchTarget',
        params: {
          gateway: this.getNodeName(gateway.id),
          target: this.getNodeName(target),
          count: ids.length,
        },
        nodeIds: [gateway.id, target],
        connectionIds: ids,
      })
    }
  }

  private findMatchingConvergence(forkGatewayId: string, gatewayType: string): string | undefined {
    const graphNode = this.graph.get(forkGatewayId)
    if (!graphNode) return undefined

    const branches = graphNode.neighbors
    if (branches.length < 2) return undefined

    const reachableByBranch = branches.map((branchStart) =>
      collectReachableNodes([branchStart], (nodeId) => this.graph.get(nodeId)?.neighbors ?? [])
    )
    const [firstBranch, ...remainingBranches] = reachableByBranch

    let terminalConvergence: string | undefined
    for (const nodeId of firstBranch) {
      if (!remainingBranches.every((reachable) => reachable.has(nodeId))) continue
      if (!this.isMatchingConvergence(nodeId, gatewayType)) continue
      if (this.nodeMap.get(nodeId)?.type === gatewayType) return nodeId
      terminalConvergence ??= nodeId
    }

    return terminalConvergence
  }

  private validateBpmnParallelJoin(forkGatewayId: string, joinGatewayId: string): void {
    const branches = this.connectionIndex.outgoing.get(forkGatewayId) ?? []
    const incoming = this.connectionIndex.incoming.get(joinGatewayId) ?? []
    const incomingBySource = indexConnections(incoming).outgoing
    const assignedIncoming = new Set<string>()
    const distinctBranchArrivals = branches.every((branch) => {
      // Empty branches still have distinct sequence-flow identities.
      const arrivals =
        branch.targetId === joinGatewayId
          ? [branch.id]
          : [
              ...collectReachableNodes([branch.targetId], (nodeId) =>
                nodeId === joinGatewayId ? [] : (this.graph.get(nodeId)?.neighbors ?? [])
              ),
            ].flatMap((nodeId) =>
              (incomingBySource.get(nodeId) ?? []).map((connection) => connection.id)
            )
      if (arrivals.length !== 1 || assignedIncoming.has(arrivals[0])) return false
      assignedIncoming.add(arrivals[0])
      return true
    })
    if (distinctBranchArrivals && assignedIncoming.size === incoming.length) return

    this.issues.push({
      level: ValidationLevel.ERROR,
      type: 'property',
      code: 'bpmn.gateway.parallelJoinBranchMismatch',
      params: { fork: this.getNodeName(forkGatewayId), join: this.getNodeName(joinGatewayId) },
      nodeIds: [forkGatewayId, joinGatewayId],
      connectionIds: incoming.map((connection) => connection.id),
    })
  }

  private isMatchingConvergence(nodeId: string, gatewayType: string): boolean {
    const node = this.nodeMap.get(nodeId)
    if (node?.type === 'end' || node?.type === 'bpmn:EndEvent') return true
    if (node?.type !== gatewayType) return false
    const graphNode = this.graph.get(nodeId)
    return Boolean(graphNode && graphNode.inDegree > 1 && graphNode.outDegree === 1)
  }

  private getNodeName(nodeId: string): string {
    const node = this.nodeMap.get(nodeId)
    return node?.name || nodeId
  }

  private startNodes(): BaseNode[] {
    return this.flowDef.nodes.filter(
      (node) => node.type === 'start' || node.type === 'bpmn:StartEvent'
    )
  }

  private endNodes(): BaseNode[] {
    return this.flowDef.nodes.filter((node) => node.type === 'end' || node.type === 'bpmn:EndEvent')
  }
}

export function validateProcessTopology(
  flowDef: UnifiedProcessDefinition
): TopologyValidationResult {
  const containers = [flowContainer(flowDef, undefined)]
  flowDef.nodes
    .filter(
      (node) =>
        node.type === 'bpmn:SubProcess' ||
        node.type === 'subBpm' ||
        node.type === 'while' ||
        node.type === 'foreach'
    )
    .forEach((container) => {
      containers.push(flowContainer(flowDef, container.id))
    })
  const issues = containers.flatMap(
    (definition) => new ProcessTopologyValidator(definition).validate().issues
  )
  const executableNodeIds = new Set(
    flowDef.nodes.filter((node) => node.type !== 'note').map((node) => node.id)
  )
  // Inspect authored edges because scope projections omit missing endpoints.
  const orphanEdges = flowDef.connections.filter(
    (connection) =>
      !executableNodeIds.has(connection.sourceId) || !executableNodeIds.has(connection.targetId)
  )
  if (orphanEdges.length > 0) {
    issues.push({
      level: ValidationLevel.ERROR,
      type: 'orphan-edge',
      params: { count: orphanEdges.length },
      nodeIds: [],
      connectionIds: orphanEdges.map((connection) => connection.id),
    })
  }
  const errorCount = issues.filter((issue) => issue.level === ValidationLevel.ERROR).length
  const warningCount = issues.filter((issue) => issue.level === ValidationLevel.WARNING).length
  const infoCount = issues.filter((issue) => issue.level === ValidationLevel.INFO).length
  return {
    valid: errorCount === 0,
    issues,
    errorCount,
    warningCount,
    infoCount,
  }
}

function flowContainer(
  flowDef: UnifiedProcessDefinition,
  parentId: string | undefined
): UnifiedProcessDefinition {
  if (flowDef.type === 'BPMN') {
    const nodes = flowDef.nodes.filter((node) => node.parentId === parentId)
    const nodeIds = new Set(nodes.map((node) => node.id))
    return {
      ...flowDef,
      nodes,
      connections: flowDef.connections.filter(
        (connection) => nodeIds.has(connection.sourceId) && nodeIds.has(connection.targetId)
      ),
    }
  }

  const nodes = flowDef.nodes.filter((node) => node.parentId === parentId)
  const nodeIds = new Set(nodes.map((node) => node.id))
  return {
    ...flowDef,
    nodes,
    connections: flowDef.connections.filter(
      (connection) => nodeIds.has(connection.sourceId) && nodeIds.has(connection.targetId)
    ),
  }
}
