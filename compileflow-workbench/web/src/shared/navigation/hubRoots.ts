import { isRouteWithin, matchesRoute, ROUTES } from '@/shared/navigation/routes'

const HUB_ROOTS = new Set<string>([ROUTES.HOME, ROUTES.LEARN, ROUTES.BUILD, ROUTES.OPERATE])

export function isHubRootPath(pathname: string): boolean {
  return Array.from(HUB_ROOTS).some((root) => matchesRoute(pathname, root))
}

export type SidebarDomain = 'learn' | 'operate'

/** Sidebar visibility belongs to the current route, not to mounted component state. */
export function getSidebarDomain(pathname: string): SidebarDomain | null {
  if (isRouteWithin(pathname, ROUTES.OPERATE)) return 'operate'
  if (isHubRootPath(pathname)) return null
  if (isRouteWithin(pathname, ROUTES.LEARN)) return 'learn'
  return null
}
