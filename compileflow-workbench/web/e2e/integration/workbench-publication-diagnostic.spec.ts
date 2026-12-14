import { expect, test } from '@playwright/test'

import type { components } from '../../src/shared/contracts/generated/workbenchServerOpenApi'

import { apiHeaders, browserUrl, serverUrl } from './support/integrationRuntime'
import { markerBpmnProcessXml } from './support/markerProcess'
import { expectJson, postJson } from './support/workbenchApi'

type Draft = { code: string; revision: string; xml: string }

for (const stale of [false, true]) {
  test(`publication diagnostic ${stale ? 'rejects a changed draft revision' : 'locates the exact rejected node'}`, async ({
    page,
    request,
  }) => {
    test.skip(!browserUrl, 'Browser integration is required')
    test.setTimeout(90_000)
    const code = `diagnostic.location.${crypto.randomUUID()}`
    const xml = markerBpmnProcessXml(code, 'review').replace(' scriptFormat="qlexpress"', '')
    const draft = await postJson<Draft>(request, '/api/processes', {
      code,
      name: code,
      type: 'BPMN',
      xml,
      tags: [],
    })
    let current = draft
    const writes: string[] = []
    page.on('request', (r) => {
      const path = new URL(r.url()).pathname
      if (path.startsWith('/api/processes') && r.method() !== 'GET')
        writes.push(r.method() + ' ' + path)
    })
    try {
      await page.goto(`${browserUrl}/operate/processes?keyword=${encodeURIComponent(code)}`)
      const row = page.getByRole('row').filter({ hasText: code })
      await expect(row).toHaveCount(1)
      await row.getByRole('button', { name: /更多:/ }).click()
      const publish = page.getByRole('menuitem', { name: /发布$/ })
      await expect(publish).toBeVisible()
      const [response] = await Promise.all([
        page.waitForResponse(
          (r) =>
            r.request().method() === 'POST' &&
            new URL(r.url()).pathname === `/api/processes/${code}/publish`,
          { timeout: 15000 }
        ),
        publish.click(),
      ])
      expect(response.status()).toBe(422)
      const body = await response.json()
      expect(body.preflight.code).toBe(code)
      expect(
        body.preflight.items.some(
          (stage: { diagnostic?: { nodeId?: string } }) => stage.diagnostic?.nodeId === 'MarkerTask'
        )
      ).toBeTruthy()
      const locate = page.getByRole('button', { name: '在设计器中定位 MarkerTask', exact: true })
      await expect(locate).toBeVisible()
      if (stale) {
        current = await expectJson<Draft>(
          await request.put(`${serverUrl}/api/processes/${code}`, {
            headers: apiHeaders(),
            data: {
              name: code,
              xml: xml.replace('name="Marker"', 'name="Updated marker"'),
              tags: [],
              expectedRevision: draft.revision,
            },
          })
        )
        expect(current.revision).not.toBe(draft.revision)
      }
      await locate.click()
      await expect(page.locator('.x6-graph')).toBeVisible()
      await expect(page.getByText(/发布诊断 ·/)).toBeVisible()
      if (stale) {
        await expect(
          page.getByText('草稿版本已变化。请重新校验当前流程，旧诊断不再适用。')
        ).toBeVisible()
        await expect(page.locator('.studio-node-summary')).toHaveCount(0)
        await expect(page.getByRole('button', { name: '定位节点', exact: true })).toHaveCount(0)
      } else {
        await expect(page.locator('.studio-node-summary')).toContainText('MarkerTask')
        await expect(page.locator('.x6-widget-selection-box')).toHaveCount(1)
        await expect(page.getByRole('button', { name: '定位节点', exact: true })).toBeVisible()
      }
      expect(writes).toEqual([`POST /api/processes/${code}/publish`])
      const retained = await expectJson<Draft>(
        await request.get(`${serverUrl}/api/processes/${code}`, { headers: apiHeaders() })
      )
      expect(retained.revision).toBe(current.revision)
    } finally {
      await request.delete(`${serverUrl}/api/processes/${code}`, {
        headers: apiHeaders(),
        params: { expectedRevision: current.revision },
      })
    }
  })
}

type Schemas = components['schemas']

test('publication check reviews pinned child calls before a separate publish on a narrow screen', async ({
  page,
  request,
}) => {
  test.skip(!browserUrl, 'Browser integration is required')
  test.setTimeout(90_000)
  await page.setViewportSize({ width: 375, height: 812 })
  await page.emulateMedia({ reducedMotion: 'reduce' })
  const code = `check.quote.${crypto.randomUUID()}`
  const child = `check.pricing.${crypto.randomUUID()}`
  const drafts: Draft[] = []
  const createDraft = async (id: string, xml: string) => {
    const draft = await postJson<Draft>(request, '/api/processes', {
      code: id,
      name: id,
      type: 'TBBPM',
      xml,
      tags: [],
    })
    drafts.push(draft)
    return draft
  }
  const versions = async () =>
    expectJson<Schemas['ProcessVersionListResponse']>(
      await request.get(`${serverUrl}/api/processes/${code}/versions`, { headers: apiHeaders() })
    )
  try {
    const leaf = await createDraft(
      child,
      `<bpm code="${child}">
      <start id="start"><transition to="end"/></start><end id="end"/>
    </bpm>`
    )
    const childVersion = await postJson<Schemas['ProcessVersionResponse']>(
      request,
      `/api/processes/${child}/publish`,
      { expectedRevision: leaf.revision },
      { 'Idempotency-Key': crypto.randomUUID() }
    )
    const draft = await createDraft(
      code,
      `<bpm code="${code}">
      <start id="start"><transition to="priceOrder"/></start>
      <bpmCall id="priceOrder" code="${child}" version="${childVersion.version}">
        <transition to="end"/>
      </bpmCall>
      <end id="end"/>
    </bpm>`
    )
    const writes: string[] = []
    page.on('request', (r) => {
      const path = new URL(r.url()).pathname
      if (path.startsWith('/api/') && r.method() !== 'GET') writes.push(r.method() + ' ' + path)
    })
    await page.goto(`${browserUrl}/operate/processes?keyword=${encodeURIComponent(code)}`)
    const more = page.getByRole('button', { name: '更多: ' + code, exact: true })
    const perform = async (name: RegExp, endpoint: string) => {
      await more.click()
      const item = page.getByRole('menuitem', { name })
      // click() can scroll a misplaced popup into view and mask an alignment bug.
      await expect(item).toBeInViewport({ ratio: 1 })
      const response = page.waitForResponse(
        (r) =>
          r.request().method() === 'POST' &&
          new URL(r.url()).pathname === `/api/processes/${code}/${endpoint}`
      )
      await item.click()
      return response
    }
    const checked = await perform(/发布检查$/, 'publication-preview')
    const preview = await expectJson<Schemas['ProcessPublicationPreviewResponse']>(checked)
    const key = checked.request().headers()['idempotency-key']
    expect(key).toMatch(/\S+/)
    expect(checked.request().postDataJSON()).toEqual({ expectedRevision: draft.revision })
    expect(preview).toMatchObject({
      processCode: code,
      revision: draft.revision,
      alreadyPublished: false,
      callBindings: [
        {
          callSiteId: 'priceOrder',
          namespace: 'default',
          processCode: child,
          version: childVersion.version,
        },
      ],
    })
    const dialog = page.getByRole('dialog', { name: '发布检查', exact: true })
    await expect(dialog.getByText('发布检查通过', { exact: true })).toBeVisible()
    for (const text of [
      draft.revision,
      preview.version,
      preview.artifactDigest,
      'priceOrder',
      `default/${child}@${childVersion.version}`,
    ]) {
      await expect(dialog).toContainText(text)
    }
    await expect(dialog).toHaveCSS('transform', 'none')
    expect(
      await dialog.evaluate((element) => element.scrollWidth - element.clientWidth)
    ).toBeLessThanOrEqual(1)
    await dialog.getByRole('button', { name: '返回草稿列表' }).click()
    await expect(dialog).toHaveCount(0)
    expect(writes).toEqual([`POST /api/processes/${code}/publication-preview`])
    expect((await versions()).data).toEqual([])
    const published = await perform(/发布$/, 'publish')
    expect(published.request().headers()['idempotency-key']).toBe(key)
    expect(published.request().postDataJSON()).toEqual(checked.request().postDataJSON())
    expect(await expectJson<Schemas['ProcessVersionResponse']>(published)).toMatchObject({
      processCode: code,
      version: preview.version,
    })
    expect((await versions()).data).toHaveLength(1)
    const saved = await expectJson<Schemas['PublishedProcessVersionDetailResponse']>(
      await request.get(
        `${serverUrl}/api/published-processes/${code}/versions/${preview.version}`,
        { headers: apiHeaders() }
      )
    )
    expect(saved.artifactDigest).toBe(preview.artifactDigest)
    expect(saved.callBindings).toEqual(preview.callBindings)
  } finally {
    for (const draft of drafts) {
      await request.delete(`${serverUrl}/api/processes/${draft.code}`, {
        headers: apiHeaders(),
        params: { expectedRevision: draft.revision },
      })
    }
  }
})

test('publication check locates a classpath call without saving or publishing the draft', async ({
  page,
  request,
}) => {
  test.skip(!browserUrl, 'Browser integration is required')
  test.setTimeout(90_000)
  const code = `check.local.${crypto.randomUUID()}`
  const draft = await postJson<Draft>(request, '/api/processes', {
    code,
    name: code,
    type: 'TBBPM',
    tags: [],
    xml: `<bpm code="${code}" name="Quote">
      <start id="start" name="Start" g="20,80,32,32"><transition to="priceOrder"/></start>
      <bpmCall id="priceOrder" code="example.pricing" name="Price"
               classpath="flows/price.bpm" g="100,70,140,48"><transition to="end"/></bpmCall>
      <end id="end" name="End" g="300,80,32,32"/>
    </bpm>`,
  })
  const path = '/api/processes/' + code
  const writes: string[] = []
  page.on('request', (r) => {
    const endpoint = new URL(r.url()).pathname
    if (endpoint.startsWith('/api/') && r.method() !== 'GET')
      writes.push(r.method() + ' ' + endpoint)
  })
  try {
    await page.goto(`${browserUrl}/operate/processes?keyword=${encodeURIComponent(code)}`)
    await page.getByRole('button', { name: '更多: ' + code, exact: true }).click()
    const [response] = await Promise.all([
      page.waitForResponse((r) => new URL(r.url()).pathname === path + '/publication-preview'),
      page.getByRole('menuitem', { name: /发布检查$/ }).click(),
    ])
    expect(response.status()).toBe(422)
    expect(await response.json()).toMatchObject({
      code: 'PUBLICATION_EXACT_VERSION_REQUIRED',
      processCode: code,
      revision: draft.revision,
      nodeId: 'priceOrder',
    })
    const dialog = page.getByRole('dialog', { name: '发布检查', exact: true })
    await expect(dialog).toContainText('请为子流程指定已发布的精确版本')
    await expect(dialog).not.toContainText('flows/price.bpm')
    await dialog.getByRole('button', { name: '在设计器中定位 priceOrder', exact: true }).click()
    await expect(page.getByText(/发布诊断 · PUBLICATION_EXACT_VERSION_REQUIRED/)).toBeVisible()
    await expect(page.locator('.studio-node-summary')).toContainText('priceOrder')
    await expect(page.locator('.x6-widget-selection-box')).toHaveCount(1)
    expect(writes).toEqual(['POST ' + path + '/publication-preview'])
    const saved = await expectJson<Draft>(
      await request.get(serverUrl + path, { headers: apiHeaders() })
    )
    expect(saved.revision).toBe(draft.revision)
    const versions = await expectJson<Schemas['ProcessVersionListResponse']>(
      await request.get(serverUrl + path + '/versions', { headers: apiHeaders() })
    )
    expect(versions.data).toEqual([])
  } finally {
    await request.delete(serverUrl + path, {
      headers: apiHeaders(),
      params: { expectedRevision: draft.revision },
    })
  }
})
