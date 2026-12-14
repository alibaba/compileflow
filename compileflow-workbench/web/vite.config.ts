import { createHash } from 'node:crypto'
import { createRequire } from 'node:module'
import path from 'node:path'

import react from '@vitejs/plugin-react'
import { defineConfig, loadEnv } from 'vite'

import { resolveBuildConfig } from './src/shared/config/buildConfigSchema'
import { createThirdPartyNotices } from './thirdPartyNotices'

const require = createRequire(import.meta.url)
const WEB_PACKAGE_VERSION = (require('./package.json') as { version: string }).version
const DEFAULT_DEV_GATEWAY_PORT = 3001

function resolveDevGatewayPort(value: string | undefined): number {
  if (value === undefined) {
    return DEFAULT_DEV_GATEWAY_PORT
  }
  const normalized = value.trim()
  if (!/^\d+$/.test(normalized)) {
    throw new Error('COMPILEFLOW_DEV_GATEWAY_PORT must be an integer between 1 and 65535')
  }
  const port = Number(normalized)
  if (!Number.isSafeInteger(port) || port < 1 || port > 65_535) {
    throw new Error('COMPILEFLOW_DEV_GATEWAY_PORT must be an integer between 1 and 65535')
  }
  return port
}

function buildConnectSrc(isProduction: boolean): string {
  const origins = new Set<string>(["'self'"])
  if (!isProduction) {
    origins.add('http://localhost:*')
    origins.add('http://127.0.0.1:*')
    origins.add('ws://localhost:*')
    origins.add('ws://127.0.0.1:*')
  }
  return Array.from(origins).join(' ')
}

function buildContentSecurityPolicy(connectSrc: string, isProd: boolean): string {
  const scriptSrc = isProd ? "'self'" : "'self' 'unsafe-inline' 'unsafe-eval'"
  return [
    "default-src 'self'",
    `script-src ${scriptSrc}`,
    "style-src 'self' 'unsafe-inline'",
    "img-src 'self' data: https:",
    "font-src 'self' data:",
    `connect-src ${connectSrc}`,
    // Monaco language workers are served as same-origin Vite worker modules / blobs.
    "worker-src 'self' blob:",
    "frame-src 'self'",
    "object-src 'none'",
    "base-uri 'self'",
    "form-action 'self'",
  ].join('; ')
}

// Compress related page styles together on first use. The designer only needs
// the compact semantic list, so it should not fetch the full page layout.
function pageStyles(pathname: string): string | undefined {
  if (pathname.includes('/src/operate/')) return 'operations-styles'
  if (pathname.includes('/src/learn/')) return 'learn-styles'
  if (pathname.includes('/src/shared/components/page/') && !pathname.includes('/Semantic')) {
    return 'page-layout-styles'
  }
  return undefined
}

function manualChunks(id: string): string | undefined {
  const normalized = id.split(path.sep).join('/')
  if (normalized.endsWith('.module.css')) return pageStyles(normalized)
  if (!normalized.includes('/node_modules/')) return undefined

  if (
    normalized.includes('/react/') ||
    normalized.includes('/react-dom/') ||
    normalized.includes('/react-router-dom/')
  ) {
    return 'vendor-react'
  }

  if (
    normalized.includes('/@reduxjs/toolkit/') ||
    normalized.includes('/react-redux/') ||
    normalized.includes('/redux-undo/')
  ) {
    return 'vendor-redux'
  }

  if (normalized.includes('/@antv/x6/') || normalized.includes('/@antv/x6-react-shape/')) {
    return 'vendor-x6'
  }

  // Let designer-only Lodash stay with the lazy designer chunks.
  if (normalized.includes('/axios/') || normalized.includes('/dayjs/')) {
    return 'vendor-utils'
  }

  return undefined
}

// https://vitejs.dev/config/
export default defineConfig(({ mode }) => {
  const fileEnv = loadEnv(mode, process.cwd(), 'VITE_COMPILEFLOW_')
  // Explicit shell overrides take precedence over local env files.
  const env = {
    ...fileEnv,
    VITE_COMPILEFLOW_WORKBENCH_MODE:
      process.env.VITE_COMPILEFLOW_WORKBENCH_MODE ?? fileEnv.VITE_COMPILEFLOW_WORKBENCH_MODE,
    VITE_COMPILEFLOW_BASE_PATH:
      process.env.VITE_COMPILEFLOW_BASE_PATH ?? fileEnv.VITE_COMPILEFLOW_BASE_PATH,
    VITE_COMPILEFLOW_OPERATE_MODE:
      process.env.VITE_COMPILEFLOW_OPERATE_MODE ?? fileEnv.VITE_COMPILEFLOW_OPERATE_MODE,
    VITE_COMPILEFLOW_DEBUG: process.env.VITE_COMPILEFLOW_DEBUG ?? fileEnv.VITE_COMPILEFLOW_DEBUG,
    VITE_COMPILEFLOW_USE_BUILT_IN_EXAMPLES:
      process.env.VITE_COMPILEFLOW_USE_BUILT_IN_EXAMPLES ??
      fileEnv.VITE_COMPILEFLOW_USE_BUILT_IN_EXAMPLES,
  }
  const buildConfig = resolveBuildConfig({ ...env, MODE: mode }, WEB_PACKAGE_VERSION)
  const isDeploymentBuild = buildConfig.buildMode === 'production'
  const connectSrc = buildConnectSrc(isDeploymentBuild)
  const contentSecurityPolicy = buildContentSecurityPolicy(connectSrc, isDeploymentBuild)
  const apiTarget =
    buildConfig.operateMode === 'mock'
      ? `http://127.0.0.1:${resolveDevGatewayPort(process.env.COMPILEFLOW_DEV_GATEWAY_PORT)}`
      : (process.env.COMPILEFLOW_API_PROXY_TARGET ?? 'http://127.0.0.1:8080')

  const notices = createThirdPartyNotices(
    __dirname,
    [
      path.dirname(require.resolve('vite/package.json')),
      path.dirname(
        require.resolve('esbuild/package.json', {
          paths: [path.dirname(require.resolve('vite/package.json'))],
        })
      ),
    ],
    []
  )

  return {
    base: buildConfig.basePath,
    css: {
      modules: {
        // Keep readable local names and one stable suffix per file across machines and line edits.
        generateScopedName: isDeploymentBuild
          ? (name, filename) => {
              const file = path.relative(__dirname, filename).split(path.sep).join('/')
              const scope = createHash('sha256').update(file).digest('base64url').slice(0, 8)
              return `_${name}_${scope}`
            }
          : undefined,
      },
    },
    envPrefix: 'VITE_COMPILEFLOW_',
    plugins: [
      react(),
      notices.main,
      {
        name: 'workbench-csp',
        transformIndexHtml() {
          return [
            {
              tag: 'meta',
              attrs: {
                'http-equiv': 'Content-Security-Policy',
                content: contentSecurityPolicy,
              },
              injectTo: 'head-prepend',
            },
          ]
        },
      },
    ],
    worker: { plugins: () => [notices.worker()] },
    resolve: {
      alias: {
        '@': path.resolve(__dirname, './src'),
        '@shell': path.resolve(__dirname, './src/shell'),
        '@learn': path.resolve(__dirname, './src/learn'),
        '@operate': path.resolve(__dirname, './src/operate'),
        '@shared': path.resolve(__dirname, './src/shared'),
      },
      dedupe: ['@antv/x6', 'react', 'react-dom'],
    },
    define: {
      __COMPILEFLOW_APP_VERSION__: JSON.stringify(WEB_PACKAGE_VERSION),
      __COMPILEFLOW_STANDALONE__: JSON.stringify(buildConfig.workbenchMode === 'standalone'),
      'process.env': {},
    },
    server: {
      port: 5173,
      host: '127.0.0.1',
      watch: {
        ignored: ['**/playwright-report/**', '**/test-results/**'],
      },
      proxy:
        buildConfig.workbenchMode === 'standalone'
          ? undefined
          : {
              '/api': apiTarget,
              '/health':
                buildConfig.operateMode === 'mock'
                  ? apiTarget
                  : {
                      target: apiTarget,
                      rewrite: () => '/actuator/health',
                    },
            },
    },
    build: {
      outDir: 'dist',
      manifest: true,
      modulePreload: {
        // Let import() request its own chunk. In WebKit a failed preload of that
        // same URL can prevent a retry. Keep parallel preloads of its dependencies.
        resolveDependencies: (url, dependencies, { hostType }) =>
          hostType === 'js'
            ? dependencies.filter((dependency) => dependency !== url)
            : dependencies,
      },
      sourcemap: !isDeploymentBuild,
      rollupOptions: {
        output: {
          manualChunks,
          chunkFileNames: 'assets/js/[name]-[hash].js',
          entryFileNames: 'assets/js/[name]-[hash].js',
          assetFileNames: 'assets/[ext]/[name]-[hash].[ext]',
        },
      },
      minify: 'terser',
      terserOptions: {
        compress: {
          // Revisit simplifications exposed by the first compression pass.
          passes: 2,
          drop_console: true,
          drop_debugger: true,
        },
      },
    },
    optimizeDeps: {
      include: [
        'react',
        'react-dom',
        'react-router-dom',
        'antd',
        '@ant-design/icons',
        '@reduxjs/toolkit',
        'react-redux',
        'lodash-es',
      ],
      exclude: ['monaco-editor'],
    },
  }
})
