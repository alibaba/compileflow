import { getNodeColor } from '@/shared/styles/design-tokens'

export function nodeAccent(type: string) {
  if (!type.startsWith('bpmn:')) return getNodeColor(type)
  if (type === 'bpmn:StartEvent') return 'var(--success-main)'
  if (type === 'bpmn:EndEvent') return 'var(--error-main)'
  if (type.includes('Task')) return 'var(--color-primary)'
  if (type.includes('Gateway')) return 'var(--warning-main)'
  return 'var(--node-subprocess-main)'
}
