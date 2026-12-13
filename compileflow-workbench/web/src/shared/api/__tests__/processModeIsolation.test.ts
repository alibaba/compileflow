import { beforeEach, describe, expect, it, vi } from 'vitest'

const mocks = vi.hoisted(() => ({
  mockMode: false,
  initializeMockData: vi.fn(),
  listMockProcesses: vi.fn(),
  get: vi.fn(),
}))

vi.mock('@/shared/config/buildConfig', () => ({
  isOperateMockMode: () => mocks.mockMode,
}))
vi.mock('../client', () => ({ default: { get: mocks.get } }))
vi.mock('../mockProcessData', () => {
  mocks.initializeMockData()
  return { listMockProcesses: mocks.listMockProcesses }
})

beforeEach(() => {
  vi.resetModules()
  vi.clearAllMocks()
  mocks.mockMode = false
})

describe('process API mode isolation', () => {
  it('imports and reads real drafts without initializing mock data', async () => {
    const { listProcesses } = await import('../processes')
    const response = { data: [], total: 0, page: 1, pageSize: 10 }
    mocks.get.mockResolvedValue(response)

    await expect(listProcesses()).resolves.toEqual(response)
    expect(mocks.get).toHaveBeenCalledExactlyOnceWith('/api/processes', { params: {} })
    expect(mocks.initializeMockData).not.toHaveBeenCalled()
    expect(mocks.listMockProcesses).not.toHaveBeenCalled()
  })

  it('loads the mock adapter only when a mock operation is requested', async () => {
    mocks.mockMode = true
    const { listProcesses } = await import('../processes')
    expect(mocks.initializeMockData).not.toHaveBeenCalled()
    const response = { data: [], total: 0, page: 1, pageSize: 10 }
    mocks.listMockProcesses.mockReturnValue(response)

    await expect(listProcesses({ pageSize: 10 })).resolves.toEqual(response)
    expect(mocks.initializeMockData).toHaveBeenCalledOnce()
    expect(mocks.listMockProcesses).toHaveBeenCalledExactlyOnceWith({ pageSize: 10 })
    expect(mocks.get).not.toHaveBeenCalled()
  })
})
