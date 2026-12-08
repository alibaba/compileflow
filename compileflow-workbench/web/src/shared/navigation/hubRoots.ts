import { isRouteWithin, ROUTES } from '@/shared/navigation/routes'

const HUB_ROOTS = new Set<string>([ROUTES.LEARN, ROUTES.BUILD, ROUTES.OPERATE])

export function isHubRootPath(pathname: string): boolean {
  return HUB_ROOTS.has(pathname)
}

export type SidebarDomain = 'learn' | 'operate'

/** Sidebar visibility belongs to the current route, not to mounted component state. */
export function getSidebarDomain(pathname: string, standalone: boolean): SidebarDomain | null {
  if (isHubRootPath(pathname)) return null
  if (isRouteWithin(pathname, ROUTES.LEARN)) return 'learn'
  if (!standalone && isRouteWithin(pathname, ROUTES.OPERATE)) return 'operate'
  return null
}
