import assert from 'node:assert/strict'
import { once } from 'node:events'
import { createServer } from 'node:http'
import test from 'node:test'
import {
  assertDrained,
  observeHttpAdmission,
} from './verify-async-invocation-process-lifecycle.mjs'

async function fixture(t, respond) {
  const requests = []
  const server = createServer(async (request, response) => {
    let body = ''
    for await (const chunk of request) body += chunk
    requests.push({
      method: request.method,
      url: request.url,
      apiKey: request.headers['x-api-key'],
      body: JSON.parse(body),
      socket: request.socket,
    })
    respond(response, requests.length)
  })
  server.listen(0, '127.0.0.1')
  await once(server, 'listening')
  t.after(() => {
    server.closeAllConnections()
    if (server.listening) server.close()
  })
  const path = '/api/processes/orders/async-invocations'
  const submission = {
    url: 'http://127.0.0.1:' + server.address().port + path,
    apiKey: 'local-test-key',
    body: {
      invocationId: 'graceful-test',
      params: { delay_ms: 4_000 },
      routing: { version: 'v1' },
    },
  }
  return { server, submission, requests, path }
}

test('replays the same POST over fresh connections until the listener refuses new requests', async (t) => {
  const { server, submission, requests, path } = await fixture(t, (response, count) => {
    response.writeHead(count === 2 ? 500 : 202).end()
    if (count === 3) server.close()
  })
  const evidence = await observeHttpAdmission(
    submission,
    () => true,
    () => true
  )
  assert.equal(evidence.baseline.status, 202)
  assert.deepEqual(
    evidence.observations.map((sample) => sample.status ?? sample.error),
    [500, 202, 'ECONNREFUSED', 'ECONNREFUSED']
  )
  assert.equal(evidence.closedAt, evidence.observations.at(-1).at)
  assert(evidence.closedAt >= evidence.signalAt)
  assert.equal(new Set(requests.map((request) => request.socket)).size, 3)
  for (const { method, url, apiKey, body } of requests) {
    assert.deepEqual(
      { method, url, apiKey, body },
      { method: 'POST', url: path, apiKey: submission.apiKey, body: submission.body }
    )
  }
})

for (const failure of ['timeout', 'reset', 500, 403, 503, 202]) {
  test('cannot infer closed admission from ' + failure, async (t) => {
    const { submission } = await fixture(t, (response, count) => {
      if (count === 1) return response.writeHead(202).end()
      if (failure === 'timeout') return
      if (failure === 'reset') return response.destroy()
      response.writeHead(failure).end()
    })
    await assert.rejects(
      observeHttpAdmission(
        submission,
        () => true,
        () => true,
        150
      ),
      /No confirmed admission closure/
    )
  })
}

test('an isolated timeout followed by accepted requests cannot pass', async (t) => {
  const { submission } = await fixture(t, (response, count) => {
    if (count !== 2) response.writeHead(202).end()
  })
  await assert.rejects(
    observeHttpAdmission(
      submission,
      () => true,
      () => true,
      650
    ),
    /No confirmed admission closure.*ABORT_ERR.*202/
  )
})

test('rejects a broken baseline before sending the signal', async (t) => {
  const { submission } = await fixture(t, (response) => response.writeHead(500).end())
  await assert.rejects(
    observeHttpAdmission(
      submission,
      () => assert.fail('unexpected signal'),
      () => true
    ),
    /Admission baseline failed/
  )
})

test('a dead process cannot supply proof of closure during drain', async (t) => {
  const { submission, server } = await fixture(t, (response) => response.writeHead(202).end())
  await assert.rejects(
    observeHttpAdmission(
      submission,
      () => {
        server.close()
        return true
      },
      () => false
    ),
    /No confirmed admission closure/
  )
})

test('drain must complete the same physical attempt across the closure boundary', () => {
  const running = {
    attemptId: 'attempt-1',
    workerId: 'worker-1',
    startedAt: new Date(10_000).toISOString(),
  }
  const completed = { ...running, outcome: 'succeeded', finishedAt: new Date(14_000).toISOString() }
  assertDrained(running, completed, 100, 400, 4_200)
  assert.throws(
    () => assertDrained(running, completed, 100, 4_150, 4_200),
    /span admission closure/
  )
  assert.throws(() => assertDrained(running, completed, 100, 400, 399), /Worker stopped/)
  assert.throws(() => assertDrained(running, completed, 100, 400, 3_000), /outlasted/)
  assert.throws(() =>
    assertDrained(running, { ...completed, workerId: 'worker-2' }, 100, 400, 4_200)
  )
  assert.throws(() =>
    assertDrained(running, { ...completed, attemptId: 'attempt-2' }, 100, 400, 4_200)
  )
})
