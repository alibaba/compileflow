import { beforeEach, describe, expect, it, vi } from 'vitest'

import type { WorkbenchDataExport } from '../processStorage'
import type { ProcessSnapshot, ProcessTemplate, NewStoredProcess } from '../processStorageTypes'

const mocks = vi.hoisted(() => ({
  processStorage: {
    getTemplate: vi.fn(),
    listProcesses: vi.fn(),
    listTemplates: vi.fn(),
    loadProcess: vi.fn(),
    readAll: vi.fn(),
    insertProcessIfAbsent: vi.fn(),
    insertTemplateIfAbsent: vi.fn(),
    importProcessSnapshots: vi.fn(),
  },
  logger: {
    warn: vi.fn(),
  },
}))

vi.mock('../processStorage.indexeddb', () => ({
  processStorage: mocks.processStorage,
}))

vi.mock('@/shared/logging/logger', () => ({
  logger: mocks.logger,
}))

vi.mock('@/shared/config/buildConfig', () => ({
  APP_BUILD_CONFIG: {
    appVersion: '2.0.0-test',
  },
}))

const createProcess = (id: string): NewStoredProcess => ({
  id,
  code: id.toUpperCase(),
  name: `Process ${id}`,
  type: 'BPMN',
  definition: '<definitions />',
  createdAt: 1,
  updatedAt: 2,
})

const createSnapshot = (id: string, processId: string): ProcessSnapshot => ({
  id,
  processId,
  definition: '<definitions />',
  createdAt: 3,
})

const createTemplate = (id: string): ProcessTemplate => ({
  id,
  name: `Template ${id}`,
  type: 'BPMN',
  description: 'Template',
  content: '<definitions />',
})

const createExport = (overrides: Partial<WorkbenchDataExport> = {}): WorkbenchDataExport => ({
  formatVersion: 1,
  exportedAt: 1,
  workbenchVersion: '1.0.0',
  processes: [createProcess('process-a')],
  snapshots: [createSnapshot('snapshot-a', 'process-a')],
  templates: [createTemplate('template-a')],
  ...overrides,
})

describe('processStorage import/export helpers', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    mocks.processStorage.getTemplate.mockResolvedValue(null)
    mocks.processStorage.listProcesses.mockResolvedValue([])
    mocks.processStorage.listTemplates.mockResolvedValue([])
    mocks.processStorage.loadProcess.mockResolvedValue(null)
    mocks.processStorage.readAll.mockResolvedValue({
      processes: [],
      snapshots: [],
      templates: [],
    })
    mocks.processStorage.insertProcessIfAbsent.mockResolvedValue(true)
    mocks.processStorage.insertTemplateIfAbsent.mockResolvedValue(true)
    mocks.processStorage.importProcessSnapshots.mockImplementation(async (_id, snapshots) => ({
      success: snapshots.length,
      skipped: 0,
      failed: 0,
    }))
  })

  it('exports processes, snapshots, and templates', async () => {
    const { exportAllData } = await import('../processStorage')
    mocks.processStorage.readAll.mockResolvedValue({
      processes: [createProcess('process-a')],
      snapshots: [createSnapshot('snapshot-a', 'process-a')],
      templates: [createTemplate('template-a')],
    })

    const data = await exportAllData()

    expect(data.processes).toHaveLength(1)
    expect(data.snapshots).toHaveLength(1)
    expect(data.templates).toHaveLength(1)
    expect(data.formatVersion).toBe(1)
    expect(data.workbenchVersion).toBe('2.0.0-test')
    expect(mocks.processStorage.readAll).toHaveBeenCalledOnce()
  })

  it('imports a backup with explicitly empty collections', async () => {
    const { importData } = await import('../processStorage')
    const data = createExport({ snapshots: [], templates: [] })

    await expect(importData(data)).resolves.toEqual({
      success: 1,
      skipped: 0,
      failed: 0,
    })
    expect(mocks.processStorage.insertProcessIfAbsent).toHaveBeenCalledWith(data.processes[0])
    expect(mocks.processStorage.importProcessSnapshots).not.toHaveBeenCalled()
    expect(mocks.processStorage.insertTemplateIfAbsent).not.toHaveBeenCalled()
  })

  it.each(['snapshots', 'templates'] as const)(
    'rejects missing %s before import writes',
    async (missingSection) => {
      const { importData } = await import('../processStorage')
      const incomplete: Partial<WorkbenchDataExport> = createExport()
      delete incomplete[missingSection]

      await expect(importData(incomplete)).rejects.toThrow('Invalid import data')
      expect(mocks.processStorage.insertProcessIfAbsent).not.toHaveBeenCalled()
      expect(mocks.processStorage.importProcessSnapshots).not.toHaveBeenCalled()
      expect(mocks.processStorage.insertTemplateIfAbsent).not.toHaveBeenCalled()
    }
  )

  it('preserves exact source content during import', async () => {
    const { importData } = await import('../processStorage')
    const definition = ' \n<definitions><!-- exact source --></definitions>\r\n '
    const data = createExport({
      processes: [{ ...createProcess('process-a'), definition }],
      snapshots: [{ ...createSnapshot('snapshot-a', 'process-a'), definition }],
      templates: [{ ...createTemplate('template-a'), content: definition }],
    })

    await expect(importData(data)).resolves.toEqual({
      success: 3,
      skipped: 0,
      failed: 0,
    })
    expect(mocks.processStorage.insertProcessIfAbsent).toHaveBeenCalledWith(data.processes[0])
    expect(mocks.processStorage.importProcessSnapshots).toHaveBeenCalledWith(
      'process-a',
      data.snapshots,
      data.processes[0]
    )
    expect(mocks.processStorage.insertTemplateIfAbsent).toHaveBeenCalledWith(data.templates[0])
  })

  it('round-trips empty and whitespace metadata during import', async () => {
    const { exportAllData, importData } = await import('../processStorage')
    const workspace = {
      processes: [
        {
          ...createProcess(' process-a '),
          name: ' Process A ',
          description: '',
          category: '  ',
          tags: [' tag '],
        },
      ],
      snapshots: [
        {
          ...createSnapshot(' snapshot-a ', ' process-a '),
          changeLog: '',
          tag: ' release ',
        },
      ],
      templates: [{ ...createTemplate(' template-a '), description: '', category: ' category ' }],
    }
    mocks.processStorage.readAll.mockResolvedValue(workspace)

    await expect(importData(await exportAllData())).resolves.toEqual({
      success: 3,
      skipped: 0,
      failed: 0,
    })
    expect(mocks.processStorage.insertProcessIfAbsent).toHaveBeenCalledWith(workspace.processes[0])
    expect(mocks.processStorage.importProcessSnapshots).toHaveBeenCalledWith(
      ' process-a ',
      workspace.snapshots,
      workspace.processes[0]
    )
    expect(mocks.processStorage.insertTemplateIfAbsent).toHaveBeenCalledWith(workspace.templates[0])
  })

  it('merges new records and skips duplicate processes, snapshots, and templates', async () => {
    const { importData } = await import('../processStorage')
    mocks.processStorage.insertProcessIfAbsent.mockResolvedValueOnce(false)
    mocks.processStorage.importProcessSnapshots.mockResolvedValueOnce({
      success: 0,
      skipped: 1,
      failed: 0,
    })
    mocks.processStorage.insertTemplateIfAbsent.mockResolvedValueOnce(false)

    const result = await importData(createExport())

    expect(result).toEqual({ success: 0, skipped: 3, failed: 0 })
    expect(mocks.processStorage.insertProcessIfAbsent).toHaveBeenCalledOnce()
    expect(mocks.processStorage.importProcessSnapshots).toHaveBeenCalledOnce()
    expect(mocks.processStorage.insertTemplateIfAbsent).toHaveBeenCalledOnce()
  })

  it.each(['process', 'snapshot', 'template'])(
    'rejects blank %s source before writing',
    async (kind) => {
      const { importData } = await import('../processStorage')
      const data = createExport()
      if (kind === 'process') data.processes[0]!.definition = ' \r\n '
      if (kind === 'snapshot') data.snapshots[0]!.definition = ' \r\n '
      if (kind === 'template') data.templates[0]!.content = ' \r\n '

      await expect(importData(data)).rejects.toThrow('Source content must not be blank')
      expect(mocks.processStorage.insertProcessIfAbsent).not.toHaveBeenCalled()
    }
  )

  it('counts every newly merged record', async () => {
    const { importData } = await import('../processStorage')

    await expect(importData(createExport())).resolves.toEqual({
      success: 3,
      skipped: 0,
      failed: 0,
    })
  })

  it('counts storage failures separately from duplicate IDs', async () => {
    const { importData } = await import('../processStorage')
    mocks.processStorage.insertProcessIfAbsent.mockRejectedValueOnce(new Error('quota exceeded'))
    mocks.processStorage.insertTemplateIfAbsent.mockRejectedValueOnce(new Error('write failed'))

    await expect(importData(createExport())).resolves.toEqual({
      success: 1,
      skipped: 0,
      failed: 2,
    })
  })

  it('merges snapshots in deterministic newest-first order', async () => {
    const { importData } = await import('../processStorage')
    const oldSnapshot = createSnapshot('snapshot-old', 'process-a')
    const newSnapshot = { ...createSnapshot('snapshot-new', 'process-a'), createdAt: 4 }

    await importData(createExport({ snapshots: [oldSnapshot, newSnapshot] }))

    expect(mocks.processStorage.importProcessSnapshots).toHaveBeenCalledWith(
      'process-a',
      [newSnapshot, oldSnapshot],
      createProcess('process-a')
    )
  })

  it('surfaces non-fatal snapshot write failures without aborting the import', async () => {
    const { importData } = await import('../processStorage')
    mocks.processStorage.importProcessSnapshots.mockRejectedValueOnce(new Error('write failed'))

    const result = await importData(createExport())

    expect(result).toEqual({ success: 2, skipped: 0, failed: 1 })
    expect(mocks.processStorage.insertProcessIfAbsent).toHaveBeenCalledTimes(1)
    expect(mocks.processStorage.insertTemplateIfAbsent).toHaveBeenCalledTimes(1)
    expect(mocks.logger.warn).toHaveBeenCalledWith(
      '[importData] snapshot write failed.',
      expect.objectContaining({ data: expect.objectContaining({ processId: 'process-a' }) })
    )
  })

  it.each([0, 2, 9, '1', true, null])(
    'rejects unsupported export version %s before writing data',
    async (formatVersion) => {
      const { importData } = await import('../processStorage')

      await expect(importData({ ...createExport(), formatVersion })).rejects.toThrow(
        'Unsupported export format version'
      )
      expect(mocks.processStorage.insertProcessIfAbsent).not.toHaveBeenCalled()
      expect(mocks.processStorage.importProcessSnapshots).not.toHaveBeenCalled()
      expect(mocks.processStorage.insertTemplateIfAbsent).not.toHaveBeenCalled()
    }
  )

  it('rejects ambiguous backup draft ownership before writing any records', async () => {
    const { importData } = await import('../processStorage')
    const data = createExport({
      processes: [createProcess('process-a'), { ...createProcess('process-a'), type: 'TBBPM' }],
    })
    await expect(importData(data)).rejects.toThrow('conflicting draft identity')
    expect(mocks.processStorage.insertProcessIfAbsent).not.toHaveBeenCalled()
    expect(mocks.processStorage.importProcessSnapshots).not.toHaveBeenCalled()
    expect(mocks.processStorage.insertTemplateIfAbsent).not.toHaveBeenCalled()
  })

  it('rejects malformed process records before writing data', async () => {
    const { importData } = await import('../processStorage')
    const malformed = createExport({
      processes: [{ id: 'process-a' }] as NewStoredProcess[],
    })

    await expect(importData(malformed)).rejects.toThrow('Invalid import data')
    expect(mocks.processStorage.insertProcessIfAbsent).not.toHaveBeenCalled()
  })
})
