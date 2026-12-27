import { expect, test } from '@playwright/test'

import type { components } from '../../src/shared/contracts/generated/workbenchServerOpenApi'

import { apiHeaders, browserUrl, serverUrl } from './support/integrationRuntime'
import { markerBpmnProcessXml, markerProcessXml } from './support/markerProcess'
import { expectJson, postJson } from './support/workbenchApi'

type Draft = components['schemas']['ProcessDefinitionResponse']
type Version = components['schemas']['ProcessVersionResponse']
type Execution = components['schemas']['ProcessExecutionResponse']

for (const type of ['TBBPM', 'BPMN'] as const) {
  test(`${type} keeps its process description from browser import through designer save and publication`, async ({
    page,
    request,
  }) => {
    test.skip(!browserUrl, 'COMPILEFLOW_E2E_BROWSER_URL is required for browser integration')
    test.setTimeout(120_000)
    const code = `workbench.import.${crypto.randomUUID()}`
    const description = '核对库存 & 付款'
    const xml =
      type === 'TBBPM'
        ? markerProcessXml(code, type).replace('<bpm ', '<bpm description="核对库存 &amp; 付款" ')
        : markerBpmnProcessXml(code, type).replace(
            '<extensionElements>',
            '<documentation>核对库存 &amp; 付款</documentation><extensionElements>'
          )

    await page.goto(`${browserUrl}/operate/processes`)
    const upload = page.waitForResponse(
      (response) =>
        response.request().method() === 'POST' &&
        new URL(response.url()).pathname === '/api/processes/import'
    )
    await page.locator('main input[type="file"]').setInputFiles({
      name: `${code}.xml`,
      mimeType: 'application/xml',
      buffer: Buffer.from(xml),
    })
    const imported = await expectJson<Draft>(await upload)
    expect(imported).toMatchObject({ code, type, description })

    await page.goto(
      `${browserUrl}/build/designer?source=operateProcessCode&processCode=${code}&modelType=${type.toLowerCase()}`
    )
    await expect(page.locator('.ant-tag').filter({ hasText: code }).first()).toBeVisible({
      timeout: 30_000,
    })
    const save = page.waitForResponse(
      (response) =>
        response.request().method() === 'PUT' &&
        new URL(response.url()).pathname === `/api/processes/${code}`
    )
    await page
      .getByRole('button', { name: /保存|已保存|Save/i })
      .first()
      .click()
    const saved = await expectJson<Draft>(await save)
    const stored = await expectJson<Draft>(
      await request.get(`${serverUrl}/api/processes/${code}`, { headers: apiHeaders() })
    )
    expect(stored).toMatchObject({ code, type, description, revision: saved.revision })
    const xmlDescription = await page.evaluate((text) => {
      const root = new DOMParser().parseFromString(text, 'application/xml').documentElement
      return root.localName === 'bpm'
        ? root.getAttribute('description')
        : root.querySelector('process > documentation')?.textContent
    }, stored.xml)
    expect(xmlDescription).toBe(description)

    const published = await postJson<Version>(
      request,
      `/api/processes/${code}/publish`,
      { expectedRevision: stored.revision },
      { 'Idempotency-Key': crypto.randomUUID() }
    )
    const executed = await postJson<Execution>(request, `/api/processes/${code}/execute`, {
      invocationId: `import.execute.${crypto.randomUUID()}`,
      params: {},
      routing: { version: published.version },
    })
    expect(executed).toMatchObject({ success: true, result: { version_marker: type } })
  })
}
