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
import { toError } from '@/shared/errors'

type WorkPage = Awaited<ReturnType<typeof listDurableActiveWork>>

/** Publish each resource as soon as it settles, fenced by the Run read generation. */
async function publishRead<T>(
  request: () => Promise<T>,
  isCurrent: () => boolean,
  publish: (value: T | null, error: string | null) => void
): Promise<void> {
  let value: T | null = null
  let error: string | null = null
  try {
    value = await request()
  } catch (failure) {
    error = toError(failure).message
  }
  if (isCurrent()) publish(value, error)
}

function joinErrors(...errors: (string | null)[]): string | null {
  return [...new Set(errors.filter(Boolean))].join(' · ') || null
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
  const [commandError, setError] = useState<string | null>(null)
  const [readErrors, setReadErrors] = useState<{ run: string | null; definition: string | null }>({
    run: null,
    definition: null,
  })
  const [resultError, setResultError] = useState<string | null>(null)
  const [loading, setLoading] = useState(true)
  const [pageLoading, setPageLoading] = useState({ timeline: true, work: true })
  const loadPending = useRef(false)
  const generation = useRef(0)
  const resultRequest = useRef(0)
  const pageRequests = useRef({ timeline: 0, work: 0 })
  const load = useCallback(async () => {
    const current = ++generation.current
    loadPending.current = true
    setLoading(true)
    // A result is an explicit, potentially privileged read from a single generation.
    // Never carry it (or its failure) into a newer Run view or fetch it implicitly.
    setResult(null)
    setResultError(null)
    setError(null)
    setPageLoading({ timeline: true, work: true })
    const isCurrent = () => current === generation.current
    try {
      await Promise.all([
        publishRead(
          () => getDurableRun(runId),
          isCurrent,
          (value, error) => {
            setRun(value)
            setReadErrors((errors) => ({ ...errors, run: error }))
          }
        ),
        publishRead(
          () => getDurableDefinition(runId),
          isCurrent,
          (value, error) => {
            setDefinition(value)
            setReadErrors((errors) => ({ ...errors, definition: error }))
          }
        ),
        publishRead(
          () => listDurableTimelineEvents(runId),
          isCurrent,
          (value, error) => {
            setTimeline(value)
            setPageErrors((errors) => ({ ...errors, timeline: error }))
            setPageLoading((pending) => ({ ...pending, timeline: false }))
          }
        ),
        publishRead(
          () => listDurableActiveWork(runId),
          isCurrent,
          (value, error) => {
            setWork(value)
            setPageErrors((errors) => ({ ...errors, work: error }))
            setPageLoading((pending) => ({ ...pending, work: false }))
          }
        ),
      ])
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
    setWork(null)
    setPageErrors({ timeline: null, work: null })
    setReadErrors({ run: null, definition: null })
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
    setPageLoading((pending) => ({ ...pending, [kind]: true }))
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
    } finally {
      if (isCurrent()) setPageLoading((pending) => ({ ...pending, [kind]: false }))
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
    pageLoading,
    result,
    error: joinErrors(readErrors.run, readErrors.definition, commandError, resultError),
    loading,
    load,
    more,
    retry,
    readResult,
    setError,
    generation,
  }
}
