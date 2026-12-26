import { defineRouteMiddleware } from '@astrojs/starlight/route-data'

export const onRequest = defineRouteMiddleware(({ locals }) => {
  const page = locals.starlightRoute
  const language = page.lang.startsWith('zh') ? 'zh' : 'en'
  page.sidebar = page.sidebar.map(item =>
    item.type === 'link' && item.href === 'https://compileflow.github.io/workbench/'
      ? { ...item, href: '/workbench/?lang=' + language }
      : item
  )
})
