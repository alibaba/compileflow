import { CloseOutlined, FolderOpenOutlined, FileOutlined } from '@ant-design/icons'
import { useLayoutEffect, useRef } from 'react'
import { useTranslation } from 'react-i18next'
import { useNavigate } from 'react-router-dom'

import { useAppDispatch, useAppSelector } from '@/app/hooks'
import { isStandaloneMode } from '@/shared/config/buildConfig'
import {
  openDesignerFromOperateProcessCode,
  openDesignerFromWorkspaceProcess,
} from '@/shared/navigation/designerNavigation'
import { ROUTES } from '@/shared/navigation/routes'

import {
  dismissDocumentSession,
  identifyDocument,
  type DocumentIdentity,
} from '../store/documentSessions'

import './DocumentSessionBar.css'

function revealDocumentTab(strip: HTMLElement, tab: HTMLElement) {
  const viewportLeft = strip.getBoundingClientRect().left + strip.clientLeft
  const viewportRight = viewportLeft + strip.clientWidth
  const bounds = tab.getBoundingClientRect()
  if (bounds.left < viewportLeft || bounds.width > strip.clientWidth) {
    strip.scrollLeft += bounds.left - viewportLeft
  } else if (bounds.right > viewportRight) {
    strip.scrollLeft += bounds.right - viewportRight
  }
}

export function DocumentSessionBar({ dirty }: { dirty: boolean }) {
  const { t } = useTranslation()
  const dispatch = useAppDispatch()
  const navigate = useNavigate()
  const present = useAppSelector((state) => state.editor.present)
  const sessions = useAppSelector((state) => state.editor.sessions)
  const order = useAppSelector((state) => state.editor.documentOrder)
  const active = identifyDocument(present)
  const remoteOwner = isStandaloneMode() ? 'standalone.sandbox' : 'studio.remoteDocument'
  const activeKey = active?.key
  const stripRef = useRef<HTMLDivElement>(null)
  const libraryRef = useRef<HTMLButtonElement>(null)
  const pendingFocusRef = useRef<HTMLButtonElement | null>(null)
  const activeRef = useRef<HTMLDivElement>(null)

  useLayoutEffect(() => {
    const strip = stripRef.current
    const tab = activeRef.current
    if (!strip || !tab) return

    // Reveal the active document without scrolling the surrounding page or canvas.
    const reveal = () => revealDocumentTab(strip, tab)
    reveal()

    // The strip and tab can change size independently of the selected document.
    // Scrolling alone does not trigger ResizeObserver, so users can still browse other tabs.
    if (typeof ResizeObserver === 'undefined') return
    const observer = new ResizeObserver(reveal)
    observer.observe(strip)
    observer.observe(tab)
    return () => observer.disconnect()
  }, [activeKey])

  useLayoutEffect(() => {
    const target = pendingFocusRef.current
    if (!target) return
    pendingFocusRef.current = null
    // Restore focus after removal, then reveal its final position within the strip.
    if (!target.isConnected) {
      libraryRef.current?.focus()
      return
    }
    target.focus({ preventScroll: true })
    const strip = stripRef.current
    if (strip?.contains(target)) revealDocumentTab(strip, target)
  }, [sessions])

  if (!active) return null

  const open = (item: DocumentIdentity) => {
    if (item.owner === 'local') {
      openDesignerFromWorkspaceProcess(navigate, { processId: item.id, modelType: item.modelType })
    } else {
      openDesignerFromOperateProcessCode(navigate, {
        processCode: item.id,
        modelType: item.modelType,
      })
    }
  }

  const close = (key: string, trigger: HTMLButtonElement) => {
    if (trigger.contains(document.activeElement)) {
      const entries = Array.from(stripRef.current?.children ?? [])
      const index = entries.findIndex((entry) => entry.contains(trigger))
      const neighbors = [...entries.slice(index + 1), ...entries.slice(0, index).reverse()]
      const target = neighbors
        .map((entry) => entry.querySelector<HTMLButtonElement>('.document-session-open'))
        .find((button) => button !== null)
      pendingFocusRef.current = target ?? libraryRef.current
    }
    dispatch(dismissDocumentSession(key))
  }

  return (
    <nav className="document-session-bar" aria-label={t('studio.openDocuments')}>
      <button
        type="button"
        className="document-library-link"
        ref={libraryRef}
        onClick={() => void navigate(ROUTES.BUILD)}
        aria-label={t('studio.openWorkspace')}
        title={t('studio.openWorkspace')}
      >
        <FolderOpenOutlined aria-hidden="true" />
      </button>
      <div className="document-session-strip" ref={stripRef}>
        {[active, ...sessions]
          .sort((a, b) => order.indexOf(a.key) - order.indexOf(b.key))
          .map((item) =>
            item.key === active.key ? (
              <div
                className="document-session current"
                key={item.key}
                ref={activeRef}
                aria-current="page"
              >
                <span className="document-session-type" title={active.modelType}>
                  <FileOutlined aria-hidden="true" />
                  <span className="designer-sr-only">{active.modelType}</span>
                </span>
                <span className="document-session-name" title={active.name}>
                  {active.name}
                </span>
                {dirty && (
                  <span
                    className="document-session-dirty"
                    title={t('studio.unsavedDocument')}
                    aria-label={t('studio.unsavedDocument')}
                  />
                )}
                <span className="document-session-owner">
                  {t(active.owner === 'local' ? 'studio.localDocument' : remoteOwner)}
                </span>
              </div>
            ) : (
              <div className="document-session" key={item.key}>
                <button
                  type="button"
                  className="document-session-open"
                  onClick={() => open(item)}
                  title={item.name}
                  aria-label={t('studio.switchDocument', {
                    name: item.name,
                    owner: t(item.owner === 'local' ? 'studio.localDocument' : remoteOwner),
                  })}
                >
                  <FileOutlined aria-hidden="true" />
                  <span className="document-session-name">{item.name}</span>
                  <span className="document-session-owner">
                    {t(item.owner === 'local' ? 'studio.localDocument' : remoteOwner)}
                  </span>
                </button>
                <button
                  type="button"
                  className="document-session-close"
                  onClick={(event) => close(item.key, event.currentTarget)}
                  aria-label={t('studio.closeDocument', { name: item.name })}
                  title={t('studio.closeDocument', { name: item.name })}
                >
                  <CloseOutlined aria-hidden="true" />
                </button>
              </div>
            )
          )}
      </div>
    </nav>
  )
}
