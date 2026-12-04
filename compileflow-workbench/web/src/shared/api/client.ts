// Pass AxiosError through unchanged so handleApiError can classify by status code.
// Use TIMEOUTS.API_REQUEST (30 s) as the single source of truth for HTTP timeout.
// Unwrap typed responses here while preserving Axios's response contract.
import axios, { type AxiosInstance, type AxiosRequestConfig } from 'axios'

import { isStandaloneMode } from '@/shared/config/buildConfig'
import { TIMEOUTS } from '@/shared/constants'

class ApiClient {
  private readonly client: AxiosInstance

  constructor() {
    this.client = axios.create({
      timeout: TIMEOUTS.API_REQUEST,
    })
    this.client.interceptors.request.use((config) => {
      if (isStandaloneMode())
        throw new Error('Workbench Server is not available in standalone mode')
      return config
    })
  }

  async get<T = unknown>(url: string, config?: AxiosRequestConfig): Promise<T> {
    return (await this.client.get<T>(url, config)).data
  }

  async getBlob(url: string, config?: AxiosRequestConfig): Promise<Blob> {
    return (await this.client.get<Blob>(url, { ...config, responseType: 'blob' })).data
  }

  async post<T = unknown>(url: string, data?: unknown, config?: AxiosRequestConfig): Promise<T> {
    return (await this.client.post<T>(url, data, config)).data
  }

  async postBlob(url: string, data?: unknown, config?: AxiosRequestConfig): Promise<Blob> {
    return (await this.client.post<Blob>(url, data, { ...config, responseType: 'blob' })).data
  }

  async put<T = unknown>(url: string, data?: unknown, config?: AxiosRequestConfig): Promise<T> {
    return (await this.client.put<T>(url, data, config)).data
  }

  async delete<T = unknown>(url: string, config?: AxiosRequestConfig): Promise<T> {
    return (await this.client.delete<T>(url, config)).data
  }

  async patch<T = unknown>(url: string, data?: unknown, config?: AxiosRequestConfig): Promise<T> {
    return (await this.client.patch<T>(url, data, config)).data
  }
}

export default new ApiClient()
