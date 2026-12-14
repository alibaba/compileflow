import { describe, expect, it } from 'vitest'

import { workbenchJourneyDatabase } from '../../../../playwright.shared.config'

const complete: NodeJS.ProcessEnv = {
  COMPILEFLOW_E2E_DATABASE_URL: 'jdbc:postgresql://127.0.0.1:15432/isolated_journey',
  COMPILEFLOW_E2E_DATABASE_USERNAME: 'journey_role',
  COMPILEFLOW_E2E_DATABASE_PASSWORD: '  exact test password  ',
}
const required = Object.keys(complete)

describe('journey database environment', () => {
  it.each(required)('rejects missing %s before a Server can start', (name) => {
    const env = { ...complete }
    delete env[name]
    expect(() => workbenchJourneyDatabase(env)).toThrow(`${name} is required`)
  })

  it.each(required)('rejects blank %s', (name) => {
    expect(() => workbenchJourneyDatabase({ ...complete, [name]: ' \t ' })).toThrow(
      `${name} is required`
    )
  })

  it('passes explicit database settings exactly to the Server', () => {
    expect(
      workbenchJourneyDatabase({
        ...complete,
        SPRING_DATASOURCE_URL: 'jdbc:postgresql://127.0.0.1:5432/unrelated_development',
        SPRING_DATASOURCE_USERNAME: 'unrelated_role',
        SPRING_DATASOURCE_PASSWORD: 'unrelated password',
      })
    ).toEqual({
      SPRING_DATASOURCE_URL: complete.COMPILEFLOW_E2E_DATABASE_URL,
      SPRING_DATASOURCE_USERNAME: complete.COMPILEFLOW_E2E_DATABASE_USERNAME,
      SPRING_DATASOURCE_PASSWORD: complete.COMPILEFLOW_E2E_DATABASE_PASSWORD,
    })
  })

  it('does not treat inherited application settings as explicit test configuration', () => {
    expect(() =>
      workbenchJourneyDatabase({
        SPRING_DATASOURCE_URL: 'jdbc:postgresql://127.0.0.1:5432/compileflow',
        SPRING_DATASOURCE_USERNAME: 'compileflow',
        SPRING_DATASOURCE_PASSWORD: 'application password',
      })
    ).toThrow('COMPILEFLOW_E2E_DATABASE_URL is required')
  })

  it('reports only the missing variable, without disclosing configured credentials', () => {
    const env = { ...complete, COMPILEFLOW_E2E_DATABASE_USERNAME: '' }
    let message = ''
    try {
      workbenchJourneyDatabase(env)
    } catch (error) {
      message = (error as Error).message
    }
    expect(message).toContain('COMPILEFLOW_E2E_DATABASE_USERNAME is required')
    expect(message).not.toContain(complete.COMPILEFLOW_E2E_DATABASE_PASSWORD)
    expect(message).not.toContain(complete.COMPILEFLOW_E2E_DATABASE_URL)
  })
})
