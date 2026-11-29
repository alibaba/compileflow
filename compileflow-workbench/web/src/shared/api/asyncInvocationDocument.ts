import { z } from 'zod'

const invocationMetadata = z.object({
  invocationId: z.string().min(1),
  processCode: z.string().min(1),
  status: z.enum(['queued', 'running', 'succeeded', 'dead_letter']),
  maxAttempts: z.number().int().min(1).max(100),
  routing: z.object({ namespace: z.literal('default') }).optional(),
})

/** Operational metadata and the original response, including exact business numbers. */
export type AsyncInvocationDocument = z.infer<typeof invocationMetadata> & { json: string }

export function readAsyncInvocationDocument(
  source: unknown,
  invocationId: string,
  processCode?: string
): AsyncInvocationDocument {
  if (typeof source !== 'string') throw new Error('Invalid async invocation response')
  const metadata = invocationMetadata.parse(JSON.parse(source) as unknown)
  if (
    metadata.invocationId !== invocationId ||
    (processCode !== undefined && metadata.processCode !== processCode)
  ) {
    throw new Error('Async invocation response identity did not match the request')
  }
  return { ...metadata, json: source }
}
