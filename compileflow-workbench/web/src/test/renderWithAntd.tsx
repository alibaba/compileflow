import { render, type RenderOptions } from '@testing-library/react'
import { ConfigProvider } from 'antd'
import type { PropsWithChildren, ReactElement } from 'react'

// jsdom exposes CSS transition properties but does not run transitions or emit
// their completion events. Keep state assertions deterministic with AntD's
// supported motion setting; ordinary Playwright tests exercise real animations.
function WithoutMotion({ children }: PropsWithChildren) {
  return <ConfigProvider theme={{ token: { motion: false } }}>{children}</ConfigProvider>
}

export function renderWithAntd(ui: ReactElement, options?: Omit<RenderOptions, 'wrapper'>) {
  return render(ui, { ...options, wrapper: WithoutMotion })
}
