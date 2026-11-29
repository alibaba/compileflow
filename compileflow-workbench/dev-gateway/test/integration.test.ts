import { type ChildProcessWithoutNullStreams, spawn } from 'node:child_process'
import { createInterface } from 'node:readline'

import { afterAll, beforeAll, describe, expect, it } from 'vitest'

const TEST_PORT = process.env.DEV_GATEWAY_TEST_PORT ?? '3101'
const BASE_URL = `http://127.0.0.1:${TEST_PORT}`
const DEV_GATEWAY_READY_TIMEOUT = Number.parseInt(
  process.env.DEV_GATEWAY_TEST_TIMEOUT ?? '20000',
  10
)
const VALID_PREVIEW = {
  code: 'bpm.hello-world',
  modelType: 'BPMN',
  xml: '<definitions/>',
  params: { userId: 'u-1' },
}

describe('CompileFlow Workbench Development Gateway integration', () => {
  let serverProcess: ChildProcessWithoutNullStreams

  beforeAll(async () => {
    serverProcess = spawn(process.execPath, ['--import', 'tsx', 'src/server.ts'], {
      cwd: process.cwd(),
      stdio: 'pipe',
      env: {
        ...process.env,
        NODE_ENV: 'test',
        COMPILEFLOW_DEV_GATEWAY_PORT: TEST_PORT,
        COMPILEFLOW_DEV_GATEWAY_LOG_LEVEL: 'info',
        COMPILEFLOW_DEV_GATEWAY_MAX_REQUEST_BYTES: '1024',
      },
    })

    serverProcess.stderr?.on('data', (chunk: Buffer) => {
      console.error(`[dev-gateway-test] ${chunk.toString()}`)
    })

    await waitForServer(serverProcess, DEV_GATEWAY_READY_TIMEOUT)
  }, DEV_GATEWAY_READY_TIMEOUT + 1000)

  afterAll(async () => {
    if (
      !serverProcess?.pid ||
      serverProcess.exitCode !== null ||
      serverProcess.signalCode !== null
    ) {
      return
    }
    await new Promise<void>((resolve) => {
      const forceExit = setTimeout(() => serverProcess.kill('SIGKILL'), 3000)
      serverProcess.once('close', () => {
        clearTimeout(forceExit)
        resolve()
      })
      serverProcess.kill('SIGTERM')
    })
  })

  it('exposes health and preview capabilities', async () => {
    const health = await fetch(`${BASE_URL}/health`)
    const capabilities = await fetch(`${BASE_URL}/api/execution-capabilities`)

    expect(health.status).toBe(200)
    expect(await responseJsonObject(health)).toHaveProperty('status', 'ok')
    expect(capabilities.status).toBe(200)
    expect(await responseJsonObject(capabilities)).toMatchObject({
      target: 'PROCESS',
      previewEnabled: true,
    })
  })

  it('executes the Workbench Server preview contract', async () => {
    const response = await postPreview(VALID_PREVIEW)
    const data = await responseJsonObject(response)

    expect(response.status).toBe(200)
    expect(data).toEqual({
      success: true,
      message: expect.any(String),
      traceId: expect.any(String),
      invocationId: expect.any(String),
      processCode: VALID_PREVIEW.code,
      durationMs: expect.any(Number),
      routing: { namespace: 'default' },
      result: { output: 'Mock preview result', inputParams: VALID_PREVIEW.params },
    })
  })

  it('rejects invalid preview bodies', async () => {
    const response = await postPreview({
      ...VALID_PREVIEW,
      modelType: 'UNKNOWN',
    })
    const data = await responseJsonObject(response)

    expect(response.status).toBe(400)
    expect(data.code).toBe('INVALID_ARGUMENT')
    expect(data.detail).toContain('modelType')
  })

  it('rejects malformed JSON using the shared problem contract', async () => {
    const response = await fetch(`${BASE_URL}/api/executions/preview`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: '{"code":',
    })
    const data = await responseJsonObject(response)

    expect(response.status).toBe(400)
    expect(data).toMatchObject({
      status: 400,
      instance: '/api/executions/preview',
      code: 'MALFORMED_REQUEST_BODY',
    })
    expect(response.headers.get('content-type')).toContain('application/problem+json')
  })

  it('rejects bodies above the configured development limit', async () => {
    const response = await postPreview({
      ...VALID_PREVIEW,
      xml: `<definitions>${'x'.repeat(2048)}</definitions>`,
    })
    const data = await responseJsonObject(response)

    expect(response.status).toBe(413)
    expect(data).toMatchObject({
      status: 413,
      instance: '/api/executions/preview',
      code: 'REQUEST_TOO_LARGE',
    })
  })

  it('returns problem details for routes outside the development gateway contract', async () => {
    const response = await fetch(`${BASE_URL}/api/unknown`)
    const data = await responseJsonObject(response)

    expect(response.status).toBe(404)
    expect(response.headers.get('content-type')).toContain('application/problem+json')
    expect(data).toMatchObject({
      status: 404,
      instance: '/api/unknown',
      code: 'NOT_FOUND',
    })
  })
})

function postPreview(body: unknown): Promise<Response> {
  return fetch(`${BASE_URL}/api/executions/preview`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  })
}

function waitForServer(server: ChildProcessWithoutNullStreams, timeout: number): Promise<void> {
  return new Promise((resolve, reject) => {
    const lines = createInterface({ input: server.stdout })
    const timer = setTimeout(
      () => finish(new Error(`Server did not start within ${timeout}ms`)),
      timeout
    )
    const onExit = (code: number | null, signal: NodeJS.Signals | null) =>
      finish(new Error(`Gateway exited before listening (code=${code}, signal=${signal})`))
    const finish = (error?: Error) => {
      clearTimeout(timer)
      lines.close()
      server.stdout.resume()
      server.off('error', finish)
      server.off('exit', onExit)
      if (error) reject(error)
      else resolve()
    }
    server.once('error', finish)
    server.once('exit', onExit)
    lines.on('line', (line) => {
      let event: unknown
      try {
        event = JSON.parse(line)
      } catch {
        return
      }
      // Only this child's successful listen can authorize requests to the test port.
      if (
        event !== null &&
        typeof event === 'object' &&
        'scope' in event &&
        event.scope === 'DevGateway' &&
        'message' in event &&
        event.message === 'HTTP server listening'
      ) {
        finish()
      }
    })
  })
}

async function responseJsonObject(response: Response): Promise<Record<string, unknown>> {
  const data: unknown = await response.json()
  if (data === null || typeof data !== 'object' || Array.isArray(data)) {
    throw new Error('Expected JSON object response')
  }
  return data as Record<string, unknown>
}
