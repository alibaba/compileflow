import { defineConfig } from 'astro/config'
import starlight from '@astrojs/starlight'
import sitemap from '@astrojs/sitemap'

export default defineConfig({
  site: 'https://compileflow.github.io',
  output: 'static',
  trailingSlash: 'always',
  integrations: [
    starlight({
      title: 'CompileFlow',
      disable404Route: true,
      favicon: '/brand/mark.svg',
      defaultLocale: 'root',
      locales: {
        root: { label: 'English', lang: 'en' },
        zh: { label: '简体中文', lang: 'zh-CN' },
      },
      social: [{ icon: 'github', label: 'GitHub', href: 'https://github.com/alibaba/compileflow' }],
      sidebar: [
        { label: 'Guides', translations: { zh: '指南' }, items: [{ autogenerate: { directory: 'docs' } }] },
        { label: 'Online Workbench', translations: { zh: '在线工作台' }, link: 'https://compileflow.github.io/workbench/' },
      ],
      routeMiddleware: './src/docsNavigation.ts',
      components: { EditLink: './src/components/DocSourceLink.astro' },
      customCss: ['./src/styles/docs.css'],
    }),
    sitemap(),
  ],
})
