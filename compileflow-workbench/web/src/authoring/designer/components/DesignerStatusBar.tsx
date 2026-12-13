import {
  ApartmentOutlined,
  CheckCircleOutlined,
  ClockCircleOutlined,
  LoadingOutlined,
  MinusOutlined,
  PlusOutlined,
  ShareAltOutlined,
  ZoomInOutlined,
} from '@ant-design/icons'
import type { Graph } from '@antv/x6'
import { Button, Tooltip } from 'antd'
import { memo } from 'react'
import { useTranslation } from 'react-i18next'

import { useAppSelector } from '@/app/hooks'

import { executeViewCommand } from '../canvas/viewCommands'
import { useGraphStatus } from '../hooks/useGraphStatus'
import { selectViewMode } from '../store/uiSlice'

import './DesignerStatusBar.css'

interface DesignerStatusBarProps {
  graph: Graph | null
  isModified: boolean
  isSaving: boolean
  autoSavePending?: boolean
}

const DesignerStatusBar = memo(function DesignerStatusBar({
  graph,
  isModified,
  isSaving,
  autoSavePending = false,
}: DesignerStatusBarProps) {
  const { t } = useTranslation()
  const canvasVisible = useAppSelector(selectViewMode) !== 'xml'
  const status = useGraphStatus(graph)

  const zoomIn = () => executeViewCommand(graph, 'zoom-in', canvasVisible)
  const zoomOut = () => executeViewCommand(graph, 'zoom-out', canvasVisible)
  const zoomReset = () => executeViewCommand(graph, 'actual-size', canvasVisible)
  const canZoom = Boolean(graph) && canvasVisible

  const zoomPct = Math.round(status.zoom * 100)

  const saveStatusClass = isSaving
    ? 'status-bar-save-status status-bar-save-status--saving'
    : isModified
      ? autoSavePending
        ? 'status-bar-save-status status-bar-save-status--pending'
        : 'status-bar-save-status status-bar-save-status--modified'
      : 'status-bar-save-status status-bar-save-status--saved'

  return (
    <div className="designer-status-bar">
      <Tooltip title={t('designer.statusBar.zoomOut')}>
        <Button
          type="text"
          size="small"
          icon={<MinusOutlined />}
          onClick={zoomOut}
          disabled={!canZoom}
          aria-label={t('designer.statusBar.zoomOut')}
        />
      </Tooltip>
      <Tooltip title={t('designer.statusBar.actualSizeHint')}>
        <button
          type="button"
          className="status-bar-zoom-btn"
          onClick={zoomReset}
          disabled={!canZoom}
          aria-label={t('designer.statusBar.zoomReset')}
        >
          <ZoomInOutlined />
          {zoomPct}%
        </button>
      </Tooltip>
      <Tooltip title={t('designer.statusBar.zoomIn')}>
        <Button
          type="text"
          size="small"
          icon={<PlusOutlined />}
          onClick={zoomIn}
          disabled={!canZoom}
          aria-label={t('designer.statusBar.zoomIn')}
        />
      </Tooltip>

      <div className="status-bar-divider" />

      <div className="status-bar-info">
        <Tooltip title={t('designer.statusBar.nodeCount')}>
          <span className="status-bar-stat">
            <ApartmentOutlined />
            <span>{t('designer.statusBar.nodes', { count: status.nodeCount })}</span>
          </span>
        </Tooltip>

        <div className="status-bar-divider-sm" />

        <Tooltip title={t('designer.statusBar.edgeCount')}>
          <span className="status-bar-stat">
            <ShareAltOutlined />
            <span>{t('designer.statusBar.edges', { count: status.edgeCount })}</span>
          </span>
        </Tooltip>

        <div className="status-bar-spacer" />

        <span className={saveStatusClass}>
          {isSaving ? (
            <>
              <LoadingOutlined />{' '}
              <span className="status-bar-save-label">{t('designer.statusBar.saving')}</span>
            </>
          ) : isModified ? (
            autoSavePending ? (
              <>
                <ClockCircleOutlined />{' '}
                <span className="status-bar-save-label">{t('designer.autoSave.pending')}</span>
              </>
            ) : (
              <>
                <ClockCircleOutlined />{' '}
                <span className="status-bar-save-label">{t('designer.statusBar.unsaved')}</span>
              </>
            )
          ) : (
            <>
              <CheckCircleOutlined />{' '}
              <span className="status-bar-save-label">{t('designer.statusBar.saved')}</span>
            </>
          )}
        </span>
      </div>
    </div>
  )
})

DesignerStatusBar.displayName = 'DesignerStatusBar'
export default DesignerStatusBar
