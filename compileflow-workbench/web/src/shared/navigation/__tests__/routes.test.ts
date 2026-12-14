import {
  createNewDesignerEntry,
  parseDesignerEntryDescriptor,
} from '@/shared/navigation/designerNavigation'
import {
  buildDeploymentDetailPath,
  buildDesignerRoute,
  createLearnExampleDetailPath,
  createLearnExamplesPath,
  isRouteWithin,
  matchesRoute,
  normalizeDesignerRouteProcessType,
} from '@/shared/navigation/routes'

describe('example collection routes', () => {
  it('builds a bookmarked collection URL and composes it with existing filters', () => {
    expect(createLearnExamplesPath({ bookmarked: '1' })).toBe('/learn/examples?bookmarked=1')
    const path = createLearnExamplesPath({ bookmarked: '1', search: '并行 流程', level: '0' })
    const params = new URL(path, 'https://workbench.test').searchParams
    expect(params.get('bookmarked')).toBe('1')
    expect(params.get('search')).toBe('并行 流程')
    expect(params.get('level')).toBe('0')
    expect(createLearnExamplesPath()).toBe('/learn/examples')
  })
})

describe('designer route type defaults', () => {
  it('defaults missing type to tbbpm (product primary format)', () => {
    expect(normalizeDesignerRouteProcessType(undefined)).toBe('tbbpm')
    expect(normalizeDesignerRouteProcessType(null)).toBe('tbbpm')
    expect(normalizeDesignerRouteProcessType('')).toBe('tbbpm')
  })

  it('preserves explicit bpmn / tbbpm (case-insensitive)', () => {
    expect(normalizeDesignerRouteProcessType('BPMN')).toBe('bpmn')
    expect(normalizeDesignerRouteProcessType('tbbpm')).toBe('tbbpm')
    expect(normalizeDesignerRouteProcessType(' TBBPM ')).toBe('tbbpm')
  })

  it('rejects an explicit unsupported process type', () => {
    expect(() => normalizeDesignerRouteProcessType('unknown')).toThrow(
      'Unsupported designer process type: unknown'
    )
  })

  it('bare /build/designer entry without model type opens TBBPM new process', () => {
    const entry = parseDesignerEntryDescriptor(new URLSearchParams())
    expect(entry.source).toBe('new')
    expect(entry.modelType).toBe('tbbpm')
  })

  it('createNewDesignerEntry without options is TBBPM', () => {
    expect(createNewDesignerEntry().modelType).toBe('tbbpm')
  })

  it('buildDesignerRoute without model type emits modelType=tbbpm', () => {
    expect(buildDesignerRoute()).toContain('modelType=tbbpm')
  })

  it('encodes resource ids as one path segment', () => {
    expect(createLearnExampleDetailPath('folder/example #1')).toBe(
      '/learn/examples/folder%2Fexample%20%231'
    )
    expect(buildDeploymentDetailPath('deploy/production #1')).toBe(
      '/operate/deployments/deploy%2Fproduction%20%231'
    )
  })

  it('matches complete route segments instead of lookalike prefixes', () => {
    expect(isRouteWithin('/learn/examples', '/learn')).toBe(true)
    expect(isRouteWithin('/learn-anything', '/learn')).toBe(false)
    expect(isRouteWithin('/LEARN/examples/', '/learn')).toBe(true)
  })

  it('matches exact routes using the router’s case and trailing-slash semantics', () => {
    expect(matchesRoute('/LEARN/', '/learn')).toBe(true)
    expect(matchesRoute('/build/designer/', '/build/designer')).toBe(true)
    expect(matchesRoute('/build/designer-extra', '/build/designer')).toBe(false)
    expect(matchesRoute('/build/designer/new', '/build/designer')).toBe(false)
    expect(matchesRoute('/operate/deployments/Id/', '/operate/deployments/:id')).toBe(true)
    expect(matchesRoute('/operate/deployments/', '/operate/deployments/:id')).toBe(false)
  })
})
