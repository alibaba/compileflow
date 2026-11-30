import { findBuiltInExample, listBuiltInExamples } from '@/shared/api/builtInExamples'
import apiClient from '@/shared/api/client'
import { APP_BUILD_CONFIG } from '@/shared/config/buildConfig'
import type { Example } from '@/shared/contracts'

export const getAllExamples = (): Promise<Example[]> => {
  if (APP_BUILD_CONFIG.useBuiltInExamples) {
    return Promise.resolve(listBuiltInExamples())
  }
  return apiClient.get('/api/examples')
}

export const getExample = (id: string): Promise<Example> => {
  if (APP_BUILD_CONFIG.useBuiltInExamples) {
    const example = findBuiltInExample(id)
    return example
      ? Promise.resolve(example)
      : Promise.reject(new Error(`Example not found: ${id}`))
  }
  return apiClient.get<Example>(`/api/examples/${id}`).then((example) => {
    if (example?.id !== id) throw new Error('Example response identity mismatch')
    return example
  })
}
