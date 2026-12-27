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

export function workbenchJourneyDatabase(env: NodeJS.ProcessEnv = process.env) {
  function required(name: string): string {
    const value = env[name]
    if (!value?.trim()) {
      throw new Error(`${name} is required; configure an explicit isolated journey test database`)
    }
    return value
  }

  return {
    SPRING_DATASOURCE_URL: required('COMPILEFLOW_E2E_DATABASE_URL'),
    SPRING_DATASOURCE_USERNAME: required('COMPILEFLOW_E2E_DATABASE_USERNAME'),
    SPRING_DATASOURCE_PASSWORD: required('COMPILEFLOW_E2E_DATABASE_PASSWORD'),
  }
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
