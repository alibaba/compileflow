import type { Deployment, ProcessDefinition } from '@/shared/contracts'

type Seed = {
  code: string
  name: string
  description: string
  createdAt: string
  updatedAt: string
  createdBy: string
  versions: string[]
}

export const processSeeds: Seed[] = [
  {
    code: 'agent-research-tbbpm',
    name: 'AI 跨日研究',
    description: '汇总资料、撰写简报，等待人工审核后分发报告。',
    createdAt: '2026-02-08T10:00:00Z',
    updatedAt: '2026-02-11T08:00:00Z',
    createdBy: 'operator',
    versions: ['1.0.0'],
  },
  {
    code: 'order-approval-bpmn',
    name: '订单审批流程',
    description: '核对订单并等待审批消息，确认后通知仓库。',
    createdAt: '2026-01-15T10:00:00Z',
    updatedAt: '2026-02-10T14:30:00Z',
    createdBy: 'admin',
    versions: ['1.3.0', '1.2.0'],
  },
  {
    code: 'payment-process-tbbpm',
    name: '支付处理流程',
    description: '验证支付请求，执行扣款并发送支付回执。',
    createdAt: '2026-01-20T09:00:00Z',
    updatedAt: '2026-02-09T16:35:00Z',
    createdBy: 'yusu',
    versions: ['2.0.1', '2.0.0'],
  },
  {
    code: 'user-registration-bpmn',
    name: '用户注册流程',
    description: '注册用户并发送欢迎通知。',
    createdAt: '2026-01-10T15:20:00Z',
    updatedAt: '2026-02-01T10:50:00Z',
    createdBy: 'yusu',
    versions: ['1.0.5', '1.0.4'],
  },
  {
    code: 'refund-workflow-tbbpm',
    name: '退款工作流',
    description: '核验退款申请，等待结算窗口后执行退款。',
    createdAt: '2026-01-25T13:40:00Z',
    updatedAt: '2026-02-05T10:15:00Z',
    createdBy: 'admin',
    versions: ['1.1.0', '1.0.9'],
  },
  {
    code: 'inventory-check-bpmn',
    name: '库存检查流程',
    description: '商品库存检查和预留流程',
    createdAt: '2026-01-08T08:00:00Z',
    updatedAt: '2026-02-07T14:00:00Z',
    createdBy: 'yusu',
    versions: ['1.3.2'],
  },
  {
    code: 'notification-flow-tbbpm',
    name: '消息通知流程',
    description: '选择消息渠道，推送消息并记录回执。',
    createdAt: '2026-01-18T11:30:00Z',
    updatedAt: '2026-02-09T09:20:00Z',
    createdBy: 'yusu',
    versions: ['2.1.0'],
  },
  {
    code: 'product-launch-bpmn',
    name: '商品上架流程',
    description: '新商品上架审核流程',
    createdAt: '2026-02-08T16:00:00Z',
    updatedAt: '2026-02-09T10:30:00Z',
    createdBy: 'admin',
    versions: [],
  },
  {
    code: 'coupon-distribute-tbbpm',
    name: '优惠券发放流程',
    description: '营销活动优惠券批量发放流程',
    createdAt: '2026-01-12T14:00:00Z',
    updatedAt: '2026-02-06T15:45:00Z',
    createdBy: 'yusu',
    versions: ['1.2.1'],
  },
  {
    code: 'order-cancel-bpmn',
    name: '订单取消流程',
    description: '订单取消和退款处理流程',
    createdAt: '2026-01-22T09:30:00Z',
    updatedAt: '2026-02-04T13:20:00Z',
    createdBy: 'yusu',
    versions: ['1.1.3'],
  },
  {
    code: 'customer-feedback-tbbpm',
    name: '客户反馈处理流程',
    description: '客户意见和建议收集处理流程',
    createdAt: '2025-12-20T10:00:00Z',
    updatedAt: '2026-01-15T16:00:00Z',
    createdBy: 'admin',
    versions: ['1.0.2'],
  },
]

type Step = [id: string, label: string, kind?: 'wait' | 'timer' | 'effect']

function steps(code: string, version?: string): Step[] {
  switch (code) {
    case 'agent-research-tbbpm':
      return [
        ['collectSources', '收集资料'],
        ['writeBrief', '撰写简报'],
        ['reviewBrief', '等待审核', 'wait'],
        ['deliverReport', '分发报告'],
      ]
    case 'payment-process-tbbpm':
      return [
        ['verifyPayment', '校验支付'],
        ['charge', '执行扣款', 'effect'],
        [version === '2.0.0' ? 'notify' : 'sendReceipt', '发送回执'],
      ]
    case 'refund-workflow-tbbpm':
      return [
        ['verifyRefund', '核验申请'],
        ['refundDelay', '等待结算', 'timer'],
        ['refund', '执行退款', 'effect'],
      ]
    case 'notification-flow-tbbpm':
      return [
        ['chooseChannel', '选择渠道'],
        ['notify', '推送消息'],
        ['record', '记录回执'],
      ]
    case 'coupon-distribute-tbbpm':
      return [
        ['selectCustomers', '筛选用户'],
        ['issueCoupon', '发放优惠券'],
      ]
    case 'customer-feedback-tbbpm':
      return [
        ['collect', '收集意见'],
        ['classify', '反馈分类'],
      ]
    case 'order-approval-bpmn':
      return [
        [version === '1.2.0' ? 'checkOrder' : 'verifyOrder', '核对订单'],
        ['reviewOrder', '订单审批', 'wait'],
        ['notifyWarehouse', '通知仓库'],
      ]
    case 'user-registration-bpmn':
      return [
        ['register', '注册用户'],
        [version === '1.0.4' ? 'notify' : 'welcome', '发送欢迎通知'],
      ]
    case 'inventory-check-bpmn':
      return [
        ['checkStock', '库存检查'],
        ['reserve', '预留商品'],
      ]
    case 'product-launch-bpmn':
      return [
        ['review', '审核商品'],
        ['publish', '发布商品'],
      ]
    default:
      return [
        ['cancel', '取消订单'],
        ['release', '释放库存'],
      ]
  }
}

function tbbpmSeed(code: string, name: string, tasks: Step[], version?: string) {
  const nodes = tasks.map(([id, label, kind], index) => {
    const tag = kind === 'wait' ? 'waitTask' : kind === 'timer' ? 'timerTask' : 'autoTask'
    const attributes =
      kind === 'wait'
        ? ' event="research.approved"'
        : kind === 'timer'
          ? ` duration="${version === '1.0.9' ? 'PT15M' : 'PT30M'}"`
          : ''
    const action =
      kind === 'wait' || kind === 'timer'
        ? ''
        : kind === 'effect'
          ? `<action type="bean" bean="billing" method="${id}" execution="effect"><effectPolicy recovery="manual" maxAttempts="1"/></action>`
          : `<action type="bean" bean="workflow" method="${id}" execution="replayable"/>`
    return `  <${tag} id="${id}" name="${label}" g="${150 + 190 * index},85,140,62"${attributes}>
    ${action}<transition to="${tasks[index + 1]?.[0] ?? 'end'}"/>
  </${tag}>`
  })
  return `<bpm code="${code}" name="${name}">
  <start id="start" name="Start" g="40,100,32,32"><transition to="${tasks[0][0]}"/></start>
${nodes.join('\n')}
  <end id="end" name="End" g="${150 + 190 * tasks.length},100,32,32"/>
</bpm>`
}

function bpmnSeed(code: string, name: string, tasks: Step[]) {
  const ids = ['start', ...tasks.map(([id]) => id), 'end']
  const nodes = tasks.map(([id, label, kind]) =>
    kind === 'wait'
      ? `    <bpmn:receiveTask id="${id}" name="${label}" messageRef="orderApproval"/>`
      : `    <bpmn:serviceTask id="${id}" name="${label}"><bpmn:extensionElements><cf:action type="bean" bean="workflow" method="${id}" execution="replayable"/></bpmn:extensionElements></bpmn:serviceTask>`
  )
  const edges = ids
    .slice(1)
    .map(
      (id, index) =>
        `    <bpmn:sequenceFlow id="f${index}" sourceRef="${ids[index]}" targetRef="${id}"/>`
    )
  const shapes = ids.map((id, index) => {
    const event = id === 'start' || id === 'end'
    return `      <bpmndi:BPMNShape id="${id}_di" bpmnElement="${id}"><dc:Bounds x="${48 + 186 * index}" y="${event ? 95 : 80}" width="${event ? 36 : 134}" height="${event ? 36 : 66}"/></bpmndi:BPMNShape>`
  })
  return `<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:cf="http://www.compileflow.org" xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI" xmlns:dc="http://www.omg.org/spec/DD/20100524/DC" targetNamespace="urn:demo">
  ${tasks.some(([, , kind]) => kind === 'wait') ? '<bpmn:message id="orderApproval" name="order.approved"/>' : ''}
  <bpmn:process id="${code}" name="${name}" isExecutable="true">
    <bpmn:startEvent id="start" name="Start"/>
${nodes.join('\n')}
    <bpmn:endEvent id="end" name="End"/>
${edges.join('\n')}
  </bpmn:process>
  <bpmndi:BPMNDiagram id="diagram">
    <bpmndi:BPMNPlane id="plane" bpmnElement="${code}">
${shapes.join('\n')}
    </bpmndi:BPMNPlane>
  </bpmndi:BPMNDiagram>
</bpmn:definitions>`
}

// Seed text is static. User-authored XML is retained verbatim in the publication snapshot.
export function seededDefinition(
  seed: Seed,
  revision: string,
  version = seed.versions[0]
): ProcessDefinition {
  const { code, name, createdBy, createdAt, description, updatedAt } = seed
  const type = code.endsWith('-bpmn') ? 'BPMN' : 'TBBPM'
  const tasks = steps(code, version)
  return {
    code,
    name,
    type,
    createdAt,
    createdBy,
    description,
    tags: [],
    revision,
    updatedAt: version === seed.versions[0] ? updatedAt : createdAt,
    xml: type === 'BPMN' ? bpmnSeed(code, name, tasks) : tbbpmSeed(code, name, tasks, version),
  }
}

function stableDeployment(
  id: string,
  processCode: string,
  version: string,
  routeRevision: number,
  createdAt: string,
  alias = 'production',
  baselineVersion?: string
): Deployment {
  return {
    id,
    processCode,
    version,
    alias,
    baselineVersion,
    operation: 'deploy',
    status: 'completed',
    strategy: 'all_at_once',
    revision: '2',
    baseRouteRevision: String(routeRevision - 1),
    routeRevision: String(routeRevision),
    createdAt,
    deployedAt: createdAt,
    createdBy: 'operator',
  }
}

export const mockDeployments: Deployment[] = [
  {
    id: 'deploy-001',
    processCode: 'order-approval-bpmn',
    version: '1.2.0',
    alias: 'production',
    operation: 'deploy',
    status: 'completed',
    strategy: 'all_at_once',
    revision: '2',
    baseRouteRevision: '0',
    routeRevision: '1',
    deployedAt: '2026-02-08T14:30:00Z',
    createdAt: '2026-02-08T14:25:00Z',
    createdBy: 'admin',
    notes: 'Initial production route',
  },
  {
    id: 'deploy-002',
    processCode: 'payment-process-tbbpm',
    version: '2.0.1',
    baselineVersion: '2.0.0',
    alias: 'production',
    operation: 'deploy',
    status: 'in_progress',
    strategy: 'canary',
    canaryWeightBps: 2_000,
    revision: '2',
    baseRouteRevision: '7',
    routeRevision: '8',
    createdAt: '2026-02-09T16:40:00Z',
    createdBy: 'operator',
    notes: '20 percent canary',
  },
  {
    id: 'deploy-003',
    processCode: 'user-registration-bpmn',
    version: '1.0.5',
    baselineVersion: '1.0.4',
    alias: 'staging',
    operation: 'deploy',
    status: 'completed',
    strategy: 'all_at_once',
    revision: '2',
    baseRouteRevision: '3',
    routeRevision: '4',
    deployedAt: '2026-02-01T11:00:00Z',
    createdAt: '2026-02-01T10:55:00Z',
    createdBy: 'operator',
  },
  {
    id: 'deploy-004',
    processCode: 'refund-workflow-tbbpm',
    version: '1.0.9',
    baselineVersion: '1.1.0',
    alias: 'production',
    operation: 'rollback',
    status: 'completed',
    strategy: 'all_at_once',
    revision: '2',
    baseRouteRevision: '12',
    routeRevision: '13',
    deployedAt: '2026-02-10T16:00:00Z',
    createdAt: '2026-02-10T15:59:00Z',
    createdBy: 'operator',
    notes: 'Rollback of deploy-previous',
  },

  stableDeployment('deploy-005', 'agent-research-tbbpm', '1.0.0', 1, '2026-02-11T08:15:00Z'),
  stableDeployment('deploy-006', 'payment-process-tbbpm', '2.0.0', 7, '2026-01-23T09:00:00Z'),
  stableDeployment(
    'deploy-007',
    'user-registration-bpmn',
    '1.0.4',
    3,
    '2026-01-14T09:00:00Z',
    'staging'
  ),
  stableDeployment('deploy-008', 'refund-workflow-tbbpm', '1.0.9', 11, '2026-01-27T09:00:00Z'),
  stableDeployment(
    'deploy-previous',
    'refund-workflow-tbbpm',
    '1.1.0',
    12,
    '2026-02-05T10:18:00Z',
    'production',
    '1.0.9'
  ),
]
