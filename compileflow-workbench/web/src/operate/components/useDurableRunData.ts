import { useCallback, useEffect, useRef, useState } from 'react'

import {
  getDurableDefinition,
  getDurableResult,
  getDurableRun,
  listDurableTimelineEvents,
  listDurableActiveWork,
  type DurableDefinition,
  type DurableResultDocument,
  type DurableRun,
  type DurableTimeline,
} from '@/shared/api/durable'
import { isStandaloneMode } from '@/shared/config/buildConfig'
import { toError } from '@/shared/errors'

type WorkPage = Awaited<ReturnType<typeof listDurableActiveWork>>

function available<T>(result: PromiseSettledResult<T>, fallback: T): T {
  return result.status === 'fulfilled' ? result.value : fallback
}

function readError(result: PromiseSettledResult<unknown>): string | null {
  return result.status === 'rejected' ? toError(result.reason).message : null
}

export function useDurableRunData(runId: string) {
  const [run, setRun] = useState<DurableRun | null>(null)
  const [definition, setDefinition] = useState<DurableDefinition | null>(null)
  const [timeline, setTimeline] = useState<DurableTimeline | null>(null)
  const [work, setWork] = useState<WorkPage | null>(null)
  const [pageErrors, setPageErrors] = useState<{ timeline: string | null; work: string | null }>({
    timeline: null,
    work: null,
  })
  const [result, setResult] = useState<DurableResultDocument | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [resultError, setResultError] = useState<string | null>(null)
  const [loading, setLoading] = useState(true)
  const loadPending = useRef(false)
  const generation = useRef(0)
  const resultRequest = useRef(0)
  const pageRequests = useRef({ timeline: 0, work: 0 })
  const load = useCallback(async () => {
    const current = ++generation.current
    loadPending.current = true
    setLoading(true)
    try {
      const reads = await Promise.allSettled([
        getDurableRun(runId),
        getDurableDefinition(runId),
        listDurableTimelineEvents(runId),
        listDurableActiveWork(runId),
      ])
      if (current !== generation.current) return
      const [next, source, events, active] = reads
      const nextRun = available<DurableRun | null>(next, null)
      setRun(nextRun)
      if (isStandaloneMode() && nextRun?.completedAt)
        setResult((current) => (current?.outcome === 'NOT_COMPLETED' ? null : current))
      setDefinition(available<DurableDefinition | null>(source, null))
      setTimeline(available<DurableTimeline | null>(events, null))
      setWork(available<WorkPage | null>(active, null))
      setPageErrors({ timeline: readError(events), work: readError(active) })
      const failures = [next, source].flatMap((read) => {
        const failure = readError(read)
        return failure === null ? [] : [failure]
      })
      setError(failures.length ? [...new Set(failures)].join(' · ') : null)
    } catch (failure) {
      if (current === generation.current) setError(toError(failure).message)
    } finally {
      if (current === generation.current) {
        loadPending.current = false
        setLoading(false)
      }
    }
  }, [runId])
  useEffect(() => {
    setRun(null)
    setDefinition(null)
    setTimeline(null)
    setResult(null)
    setResultError(null)
    setWork(null)
    setPageErrors({ timeline: null, work: null })
    setError(null)
    void load()
    return () => {
      generation.current += 1
    }
  }, [load])

  const readPage = async (kind: 'timeline' | 'work', cursor?: string) => {
    if (loadPending.current) return
    const current = generation.current
    const request = ++pageRequests.current[kind]
    const isCurrent = () => current === generation.current && request === pageRequests.current[kind]
    try {
      if (kind === 'timeline') {
        const next = await listDurableTimelineEvents(runId, cursor)
        if (isCurrent()) setTimeline(next)
      } else {
        const next = await listDurableActiveWork(runId, cursor)
        if (isCurrent()) setWork(next)
      }
      if (isCurrent()) setPageErrors((errors) => ({ ...errors, [kind]: null }))
    } catch (failure) {
      if (isCurrent()) setPageErrors((errors) => ({ ...errors, [kind]: toError(failure).message }))
    }
  }
  const more = async (kind: 'timeline' | 'work') => {
    const cursor = kind === 'timeline' ? timeline?.nextCursor : work?.nextCursor
    if (cursor) await readPage(kind, cursor)
  }
  const retry = (kind: 'timeline' | 'work') =>
    readPage(kind, (kind === 'timeline' ? timeline?.nextCursor : work?.nextCursor) ?? undefined)
  const readResult = async () => {
    const current = generation.current
    const request = ++resultRequest.current
    try {
      const next = await getDurableResult(runId)
      if (current === generation.current && request === resultRequest.current) {
        setResult(next)
        setResultError(null)
      }
    } catch (failure) {
      if (current === generation.current && request === resultRequest.current)
        setResultError(toError(failure).message)
    }
  }
  return {
    run,
    definition,
    timeline,
    work,
    pageErrors,
    result,
    error: [...new Set([error, resultError].filter(Boolean))].join(' · ') || null,
    loading,
    load,
    more,
    retry,
    readResult,
    setError,
    generation,
  }
}
