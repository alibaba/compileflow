import type { AxiosRequestConfig } from 'axios'

export function requireObjectJson(
  source: string,
  objectError = 'Execution input must be a JSON object'
): string {
  const parsed: unknown = JSON.parse(source)
  if (typeof parsed !== 'object' || parsed === null || Array.isArray(parsed))
    throw new Error(objectError)
  // Validate syntax and shape only. Sending this parsed value would lose numeric precision and scale.
  // Duplicate properties remain in the source for the server to reject.
  return source
}

export function executionJsonBody(
  metadata: Record<string, unknown>,
  field: 'params' | 'result',
  source?: string
): string {
  const envelope = JSON.stringify(metadata)
  if (source === undefined) return envelope
  const value = requireObjectJson(source)
  return `${envelope.slice(0, -1)}${envelope.length > 2 ? ',' : ''}"${field}":${value}}`
}

/** Keep execution values intact while retaining normal ProblemDetail handling for HTTP errors. */
export const executionJsonResponse: AxiosRequestConfig = {
  responseType: 'text',
  transformResponse: [
    (source: unknown, _headers, status) => {
      if (typeof source === 'string' && status !== undefined && status >= 400) {
        try {
          return JSON.parse(source) as unknown
        } catch {
          return source
        }
      }
      return source
    },
  ],
}
