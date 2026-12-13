import { useSyncExternalStore } from 'react'

import { executePreview } from '@/shared/api/execution'

type PreviewRequest = Parameters<typeof executePreview>[0]

// Learn and Build share a single in-flight PROCESS preview in this browser page.
// Unmounting a view does not cancel the HTTP request or release its reservation.
let pending = false
const listeners = new Set<() => void>()

function subscribe(listener: () => void) {
  listeners.add(listener)
  return () => {
    listeners.delete(listener)
  }
}

function getSnapshot() {
  return pending
}

function notify() {
  listeners.forEach((listener) => listener())
}

async function executeReserved(request: PreviewRequest) {
  try {
    return await executePreview(request)
  } finally {
    pending = false
    notify()
  }
}

function startPreview(request: PreviewRequest) {
  if (pending) return null
  pending = true
  notify()
  return executeReserved(request)
}

export function useProcessPreview() {
  return {
    executing: useSyncExternalStore(subscribe, getSnapshot),
    startPreview,
  }
}
