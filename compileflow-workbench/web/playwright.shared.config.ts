import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'

const { version } = createRequire(import.meta.url)('../package.json') as { version: string }

export function workbenchServerJar(artifact: 'server' | 'all-in-one'): string {
  return (
    process.env.COMPILEFLOW_E2E_SERVER_JAR ??
    fileURLToPath(
      new URL(`../server/target/compileflow-workbench-${artifact}-${version}.jar`, import.meta.url)
    )
  )
}

export const workbenchChineseLocale = {
  locale: 'zh-CN',
  storageState: {
    cookies: [],
    origins: [
      {
        origin: 'http://localhost:5173',
        localStorage: [{ name: 'compileflow:language', value: 'zh' }],
      },
    ],
  },
}
