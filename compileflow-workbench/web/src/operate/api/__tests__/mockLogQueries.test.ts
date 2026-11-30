import { afterEach, describe, expect, it, vi } from 'vitest'

import type { LogExportParams } from '@/shared/contracts'

import { exportLogs, getLogById, listLogs, purgeLogs } from '../logs'
import { mockLogs } from '../mockLogData'

vi.mock('@/shared/config/buildConfig', () => ({ isOperateMockMode: () => true }))

describe('mock execution log queries', () => {
  const initialLogs = mockLogs.map((log) => ({ ...log }))

  afterEach(() => mockLogs.splice(0, mockLogs.length, ...initialLogs.map((log) => ({ ...log }))))

  function log(id: string, startTime: string, endTime: string) {
    return {
      ...initialLogs[0],
      id,
      invocationId: `inv-${id}`,
      traceId: `trace-${id}`,
      startTime,
      endTime,
      durationMs: Date.parse(endTime) - Date.parse(startTime),
    }
  }

  async function expectMatchingLogs(params: LogExportParams, ids: string[]) {
    const result = await listLogs(params)
    const blob = await exportLogs(params)
    const csv = await new Promise<string>((resolve, reject) => {
      const reader = new FileReader()
      reader.onload = () => resolve(String(reader.result))
      reader.onerror = () => reject(reader.error)
      reader.readAsText(blob)
    })
    const exportedIds = csv
      .split('\n')
      .slice(1)
      .filter(Boolean)
      .map((row) => row.split(',')[0])

    expect.soft(result.data.map((row) => row.id)).toEqual(ids)
    expect.soft(result.total).toBe(ids.length)
    expect(exportedIds).toEqual(ids)
  }

  it.each([
    'processCode',
    'invocationId',
    'traceId',
    'namespace',
    'requestedVersion',
    'effectiveVersion',
    'routingSource',
    'routeAlias',
  ] as const)('applies the server text-filter contract to %s in list and export', async (field) => {
    const matching = {
      ...log('match', '2026-02-10T09:00:00Z', '2026-02-10T10:00:00Z'),
      processCode: 'orders',
      namespace: 'tenant',
      requestedVersion: 'v1',
      effectiveVersion: 'v2',
      routingSource: 'alias',
      routeAlias: 'production',
    }
    const other = {
      ...log('other', '2026-02-10T09:00:00Z', '2026-02-10T10:00:00Z'),
      processCode: 'payments',
      namespace: 'other',
      requestedVersion: 'v3',
      effectiveVersion: 'v4',
      routingSource: 'version',
      routeAlias: undefined,
      routeRevision: undefined,
    }
    mockLogs.splice(0, mockLogs.length, matching, other)
    const value = matching[field]

    await expectMatchingLogs({ [field]: ` ${value} ` }, ['match'])
    await expectMatchingLogs({ [field]: `\u0000\t${value}\r\n\u001f` }, ['match'])
    for (const absent of ['', ' \t\r\n\u0000\u001f']) {
      await expectMatchingLogs({ [field]: absent }, ['match', 'other'])
    }
    await expectMatchingLogs({ [field]: value.toUpperCase() }, [])
    for (const whitespace of ['\u00a0', '\u3000', '\ufeff']) {
      await expectMatchingLogs({ [field]: `${whitespace}${value}${whitespace}` }, [])
      await expectMatchingLogs({ [field]: whitespace }, [])
    }
  })

  it.each(['2', '9007199254740993'])(
    'matches canonical route revision %s exactly in list and export',
    async (routeRevision) => {
      mockLogs.splice(
        0,
        mockLogs.length,
        { ...log('match', '2026-02-10T09:00:00Z', '2026-02-10T10:00:00Z'), routeRevision },
        {
          ...log('other', '2026-02-10T09:00:00Z', '2026-02-10T10:00:00Z'),
          routeRevision: routeRevision === '2' ? '3' : '9007199254740992',
        }
      )
      await expectMatchingLogs({}, ['match', 'other'])
      await expectMatchingLogs({ routeRevision }, ['match'])
    }
  )

  it.each(['0', '-1', '02', '+2', '', ' ', '2 ', '9223372036854775808'])(
    'rejects invalid route revision %j in list and export',
    async (routeRevision) => {
      await expect(listLogs({ routeRevision })).rejects.toThrow(/canonical decimal integer/)
      await expect(exportLogs({ routeRevision })).rejects.toThrow(/canonical decimal integer/)
    }
  )

  it('defaults to 20 rows, orders completion ties by id, and loads details beyond the first page', async () => {
    const rows = Array.from({ length: 21 }, (_, index) =>
      log(
        `sample-${String(index).padStart(2, '0')}`,
        `2026-02-10T09:${String(index).padStart(2, '0')}:00Z`,
        '2026-02-10T10:00:00Z'
      )
    )
    mockLogs.splice(0, mockLogs.length, ...[...rows].reverse())

    const firstPage = await listLogs()
    expect(firstPage).toMatchObject({ page: 1, pageSize: 20, total: 21 })
    expect(firstPage.data.map((row) => row.id)).toEqual(rows.slice(0, 20).map((row) => row.id))

    const secondPage = await listLogs({ page: 2 })
    expect(secondPage).toMatchObject({ page: 2, pageSize: 20, total: 21 })
    expect(secondPage.data).toEqual([rows[20]])
    await expect(getLogById(rows[20].id)).resolves.toEqual(rows[20])
  })

  it('exports every matching record rather than just the default page', async () => {
    mockLogs.push(log('extra', '2026-02-08T09:00:00Z', '2026-02-08T10:00:00Z'))
    const blob = await exportLogs({})
    const csv = await new Promise<string>((resolve, reject) => {
      const reader = new FileReader()
      reader.onload = () => resolve(String(reader.result))
      reader.onerror = () => reject(reader.error)
      reader.readAsText(blob)
    })
    for (const row of mockLogs) expect(csv).toContain(row.id)
  })

  it('orders by completion even when the later completion started earlier', async () => {
    mockLogs.splice(
      0,
      mockLogs.length,
      log('later-start', '2026-02-10T11:00:00Z', '2026-02-10T11:30:00Z'),
      log('long-running', '2026-02-10T09:00:00Z', '2026-02-10T12:00:00Z')
    )

    const result = await listLogs()
    expect(result.data.map((row) => row.id)).toEqual(['long-running', 'later-start'])
  })

  it('applies both inclusive time bounds to completion timestamps', async () => {
    mockLogs.splice(
      0,
      mockLogs.length,
      log('before', '2026-02-10T08:00:00Z', '2026-02-10T09:59:59Z'),
      log('at-start', '2026-02-10T08:00:00Z', '2026-02-10T10:00:00Z'),
      log('inside', '2026-02-10T09:00:00Z', '2026-02-10T10:30:00Z'),
      log('at-end', '2026-02-10T10:45:00Z', '2026-02-10T11:00:00Z'),
      log('after', '2026-02-10T10:50:00Z', '2026-02-10T11:00:01Z')
    )

    const result = await listLogs({
      startTime: '2026-02-10T10:00:00Z',
      endTime: '2026-02-10T11:00:00Z',
    })
    expect(result.data.map((row) => row.id)).toEqual(['at-end', 'inside', 'at-start'])
    expect(result.total).toBe(3)
  })

  it('purges only calls completed before the cutoff and preserves the remaining records', async () => {
    mockLogs.splice(
      0,
      mockLogs.length,
      log('older', '2026-02-10T08:00:00Z', '2026-02-10T09:59:59Z'),
      log('at-cutoff', '2026-02-10T09:00:00Z', '2026-02-10T10:00:00Z'),
      log('long-running', '2026-02-10T08:00:00Z', '2026-02-10T11:00:00Z')
    )

    const before = '2026-02-10T10:00:00Z'
    await expect(purgeLogs({ before })).resolves.toMatchObject({
      deletedCount: 1,
      hasMore: false,
    })
    const remaining = await listLogs()
    expect(remaining.data.map((row) => row.id)).toEqual(['long-running', 'at-cutoff'])
    expect(remaining.total).toBe(2)
    await expect(getLogById('older')).rejects.toThrow('not found')
    await expect(purgeLogs({ before })).resolves.toMatchObject({
      deletedCount: 0,
      hasMore: false,
    })
  })

  it('uses Java text trimming for keywords in list and export', async () => {
    mockLogs.splice(
      0,
      mockLogs.length,
      { ...log('match', '2026-02-10T09:00:00Z', '2026-02-10T10:00:00Z'), status: 'failed' },
      log('other', '2026-02-10T09:00:00Z', '2026-02-10T10:00:00Z')
    )

    await expectMatchingLogs({ keyword: ' \tFaIlEd\r\n' }, ['match'])
    for (const whitespace of ['\u00a0', '\u3000', '\ufeff']) {
      await expectMatchingLogs({ keyword: `${whitespace}FaIlEd${whitespace}` }, [])
      await expectMatchingLogs({ keyword: whitespace }, [])
    }
    await expectMatchingLogs({ keyword: '\u0000\tFaIlEd\r\n\u001f' }, ['match'])
    await expectMatchingLogs({ keyword: '\u0000\t\r\n\u001f' }, ['match', 'other'])
  })

  it('matches status keywords case insensitively after trimming the query', async () => {
    mockLogs.splice(
      0,
      mockLogs.length,
      {
        ...log('first', '2026-02-10T09:00:00Z', '2026-02-10T10:00:00Z'),
        status: 'failed',
      },
      log('second', '2026-02-10T09:00:00Z', '2026-02-10T10:00:00Z')
    )

    const result = await listLogs({ keyword: ' FaIlEd ' })
    expect(result.data.map((row) => row.id)).toEqual(['first'])
    await expect(listLogs({ keyword: '  ' })).resolves.toMatchObject({ total: 2 })
  })
})
