import { lazy } from 'react'

import { BaseDesignerCore, type BaseDesignerProps, withDesignerWrapper } from './BaseDesigner'
import TbbpmCanvas from './TbbpmCanvas'
import TbbpmNodePalette from './TbbpmNodePalette'

import '@/shared/styles/variables.css'
import './Designer.css'

const TbbpmPropertiesPanel = lazy(() => import('./TbbpmPropertiesPanel'))

function TbbpmDesignerInner(props: BaseDesignerProps) {
  return (
    <BaseDesignerCore
      {...props}
      layoutClassName="tbbpm-designer"
      renderPalette={(graph) => <TbbpmNodePalette graph={graph} />}
      renderCanvas={(onGraphReady) => <TbbpmCanvas onGraphReady={onGraphReady} />}
      renderPropertiesPanel={() => <TbbpmPropertiesPanel />}
    />
  )
}

export default withDesignerWrapper(TbbpmDesignerInner)
