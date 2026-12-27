const externalApiUrl = process.env.COMPILEFLOW_E2E_SERVER_URL
const externalBrowserUrl = process.env.COMPILEFLOW_E2E_BROWSER_URL
export const managedIntegration = !externalApiUrl && !externalBrowserUrl

function managedPort(name: string, fallback: number): number {
  const value = process.env[name] ?? String(fallback)
  const port = Number(value)
  if (!/^\d+$/.test(value) || !Number.isInteger(port) || port < 1 || port > 65535) {
    throw new Error(`${name} must be a valid TCP port`)
  }
  return port
}

export const managedServerPort = managedPort('COMPILEFLOW_E2E_SERVER_PORT', 8080)
export const managedBrowserPort = managedPort('COMPILEFLOW_E2E_BROWSER_PORT', 4173)
if (managedIntegration && managedServerPort === managedBrowserPort) {
  throw new Error('Managed integration Server and browser ports must be distinct')
}
const managedServerUrl = `http://127.0.0.1:${managedServerPort}`
const managedBrowserUrl = `http://127.0.0.1:${managedBrowserPort}`
const directServer = managedIntegration || Boolean(externalApiUrl)
export const serverUrl = (externalApiUrl ?? externalBrowserUrl ?? managedServerUrl).replace(
  /\/+$/,
  ''
)
export const browserUrl = (
  externalBrowserUrl ?? (managedIntegration ? managedBrowserUrl : '')
).replace(/\/+$/, '')

const apiKey = process.env.COMPILEFLOW_E2E_SERVER_API_KEY ?? ''

export function apiHeaders(): Record<string, string> {
  return directServer && apiKey ? { 'X-API-Key': apiKey } : {}
}

export function hasDirectApiKey(): boolean {
  return directServer && apiKey.length > 0
}
