import {
  AimOutlined,
  ArrowLeftOutlined,
  ArrowRightOutlined,
  CloseOutlined,
  PlayCircleOutlined,
} from '@ant-design/icons'
import { Button, Flex, Tag } from 'antd'
import { type KeyboardEvent, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import { useTranslation } from 'react-i18next'

import { useAppDispatch, useAppSelector } from '@/app/hooks'
import { type PreviewGraph, projectFlowPreview } from '@/shared/processes/presentation/FlowPreview'
import { FlowScene } from '@/shared/processes/presentation/FlowScene'
import { layoutScene } from '@/shared/processes/presentation/sceneLayout'
import { nodeDisplayLabel } from '@/shared/processes/presentation/useNodeDisplayLabel'

import { revealGraphCell } from '../canvas/graphViewport'
import { useDesignerContext } from '../context'
import { selectCurrentProcess } from '../store/editorSlice'
import { selectNode } from '../store/uiSlice'

import styles from './FlowPresentation.module.css'

interface StageProps {
  graph: PreviewGraph
  name: string
  initial: string
  close: () => void
}

function cycleBranches(event: KeyboardEvent<HTMLDialogElement>, fallback: HTMLElement) {
  const target = event.target as Element
  const list = target.closest('nav') ?? fallback
  const choices = Array.from(list.querySelectorAll('button'))
  if (!choices.length) return
  event.preventDefault()
  const index = choices.findIndex((item) => item === target)
  const next = index < 0 ? 0 : index + (event.key === 'ArrowDown' ? 1 : -1)
  choices[(next + choices.length) % choices.length].focus()
}

function Stage({ graph, name, initial, close }: StageProps) {
  const { t } = useTranslation()
  const { graphRef } = useDesignerContext()
  const dispatch = useAppDispatch()
  const dialog = useRef<HTMLDialogElement>(null)
  const [selected, setSelected] = useState(initial)
  const scene = useMemo(() => layoutScene(graph), [graph])
  const nodes = useMemo(() => new Map(graph.nodes.map((node) => [node.id, node])), [graph])
  const current = nodes.get(selected) ?? graph.nodes[0]
  const incoming = graph.edges.filter((edge) => edge.targetId === current.id)
  const outgoing = graph.edges.filter((edge) => edge.sourceId === current.id)

  useLayoutEffect(() => {
    const modal = dialog.current!
    modal.showModal()
    return () => modal.close()
  }, [])

  useLayoutEffect(() => {
    dialog.current
      ?.querySelector<SVGElement>('[aria-pressed="true"]')
      ?.focus({ preventScroll: true })
  }, [current.id])

  function locate() {
    const canvas = graphRef.current
    const cell = canvas?.getCellById(current.id)
    if (!canvas || !cell?.isNode()) return
    close()
    canvas.resetSelection(cell)
    dispatch(selectNode(current.id))
    revealGraphCell(canvas, cell)
  }

  function navigate(event: KeyboardEvent<HTMLDialogElement>) {
    if (event.ctrlKey || event.metaKey || event.altKey || event.nativeEvent.isComposing) return
    const key = event.key
    const lists = event.currentTarget.querySelectorAll('nav')
    if (key === 'ArrowLeft' || key === 'ArrowRight') {
      event.preventDefault()
      const back = key === 'ArrowLeft'
      const edges = back ? incoming : outgoing
      if (edges.length === 1) setSelected(back ? edges[0].sourceId : edges[0].targetId)
      else lists[back ? 0 : 1].querySelector('button')?.focus()
    } else if (key === 'ArrowUp' || key === 'ArrowDown') {
      cycleBranches(event, lists[outgoing.length ? 1 : 0])
    }
  }

  function branches(back: boolean) {
    const edges = back ? incoming : outgoing
    const title = t(back ? 'studio.upstream' : 'studio.downstream')
    const Icon = back ? ArrowLeftOutlined : ArrowRightOutlined
    return (
      <nav aria-label={title}>
        <small>
          {title} · {edges.length}
        </small>
        {edges.map((edge) => {
          const target = nodes.get(back ? edge.sourceId : edge.targetId)!
          return (
            <button key={edge.id} type="button" onClick={() => setSelected(target.id)}>
              <Icon aria-hidden />
              <span>
                {target.name}
                <small>
                  {[edge.name, edge.condition].filter(Boolean).join(' · ') || target.id}
                </small>
              </span>
            </button>
          )
        })}
      </nav>
    )
  }

  return createPortal(
    <dialog
      className={styles.stage}
      ref={dialog}
      aria-label={t('studio.presentation')}
      onCancel={(event) => {
        event.preventDefault()
        close()
      }}
      onKeyDown={navigate}
    >
      <Flex align="center" justify="space-between" gap={12}>
        <Flex align="center" gap={10}>
          <PlayCircleOutlined style={{ color: 'var(--primary-500)', fontSize: 22 }} />
          <strong>{name}</strong>
          <Tag color="purple">{t('studio.presentationMode')}</Tag>
        </Flex>
        <Button
          type="text"
          icon={<CloseOutlined aria-hidden />}
          aria-label={t('studio.presentationExit')}
          onClick={close}
        >
          Esc
        </Button>
      </Flex>
      <div className={styles.screen}>
        <FlowScene
          scene={scene}
          graph={graph}
          label={name}
          selectedId={current.id}
          onSelect={setSelected}
          playing={false}
        />
      </div>
      <footer>
        {branches(true)}
        <Flex vertical align="center" gap={6} aria-live="polite">
          <small>
            {nodeDisplayLabel(t, current.type)} · {current.id}
          </small>
          <strong>{current.name}</strong>
          <Button type="primary" icon={<AimOutlined aria-hidden />} onClick={locate}>
            {t('studio.locateSourceNode')}
          </Button>
        </Flex>
        {branches(false)}
      </footer>
      <small>{t('studio.presentationKeys')}</small>
    </dialog>,
    document.body
  )
}

export default function FlowPresentation() {
  const { t } = useTranslation()
  const flow = useAppSelector(selectCurrentProcess)
  const selectedId = useAppSelector((state) => state.ui.selectedNodeId)
  const [open, setOpen] = useState(false)
  // Project the complete document. A neighborhood would hide real branches.
  const graph = useMemo(() => {
    if (!flow) return null
    const preview = projectFlowPreview(flow)
    if (!preview?.nodes.length) return null
    return {
      ...preview,
      nodes: preview.nodes.map((node, index) => ({
        ...node,
        name: nodeDisplayLabel(t, node.type, flow.nodes[index].name),
      })),
    }
  }, [flow, t])
  if (!graph || !flow) return null
  const start = flow.nodes.find(
    (node) => !node.parentId && (node.type === 'start' || node.type === 'bpmn:StartEvent')
  )
  return (
    <>
      <button
        type="button"
        aria-haspopup="dialog"
        aria-label={t('studio.presentation')}
        onClick={() => setOpen(true)}
      >
        <PlayCircleOutlined aria-hidden />
        {t('studio.present')}
      </button>
      {open && (
        <Stage
          graph={graph}
          name={flow.name || flow.code}
          initial={selectedId ?? start?.id ?? graph.nodes[0].id}
          close={() => setOpen(false)}
        />
      )}
    </>
  )
}
