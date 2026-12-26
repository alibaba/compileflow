import { fireEvent, render, screen, within } from '@testing-library/react'
import { Link, MemoryRouter, useNavigate } from 'react-router-dom'
import { vi } from 'vitest'

import Breadcrumb from '../Breadcrumb'

vi.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (key: string) => key,
  }),
}))

function renderTrail(path: string) {
  return render(
    <MemoryRouter initialEntries={[path]}>
      <Breadcrumb />
    </MemoryRouter>
  )
}

describe('Breadcrumb', () => {
  it.each(['/unknown', '/build/designer/new', '/operate/deployments/id/extra'])(
    'renders no trail for %s',
    (path) => {
      const { container } = renderTrail(path)
      expect(container.firstChild).toBeNull()
    }
  )

  it.each<[string, string[]]>([
    ['/learn', ['nav.learn']],
    ['/LEARN/', ['nav.learn']],
    ['/operate/deployments/', ['nav.ops', 'nav.ops.deployment']],
    ['/operate/deployments/Id/', ['nav.ops', 'nav.ops.deployment', 'nav.ops.deploymentDetail']],
    ['/learn/examples/123/', ['nav.learn', 'nav.learn.examples', 'nav.learn.exampleDetail']],
    ['/learn/examples', ['nav.learn', 'nav.learn.examples']],
    ['/build/designer', ['nav.workspace', 'nav.workspace.designer']],
    ['/learn/examples/123', ['nav.learn', 'nav.learn.examples', 'nav.learn.exampleDetail']],
  ])('derives the trail for %s from the route', (path, labels) => {
    renderTrail(path)

    const trail = within(screen.getByRole('navigation', { name: 'common.breadcrumb' }))
    for (const label of labels) expect(trail.getByText(label)).toBeInTheDocument()
    expect(trail.getByRole('link', { name: 'nav.home' })).toHaveAttribute('href', '/')
    expect(trail.queryAllByRole('link')).toHaveLength(labels.length)
    expect(trail.queryByRole('link', { name: labels[labels.length - 1] })).not.toBeInTheDocument()
  })

  it('renders ancestor destinations and keeps the current page unlinked', () => {
    renderTrail('/learn/examples/123')

    const trail = within(screen.getByRole('navigation', { name: 'common.breadcrumb' }))
    expect(trail.getByRole('link', { name: 'nav.learn' })).toHaveAttribute('href', '/learn')
    expect(trail.getByRole('link', { name: 'nav.learn.examples' })).toHaveAttribute(
      'href',
      '/learn/examples'
    )
    expect(trail.queryByRole('link', { name: 'nav.learn.exampleDetail' })).not.toBeInTheDocument()
  })

  it('follows navigation to Durable Runs and browser history without a Redux copy', () => {
    function Navigation() {
      const navigate = useNavigate()
      return (
        <>
          <Link to="/operate/durable-runs">Open Runs</Link>
          <button onClick={() => navigate(-1)}>Back</button>
          <Breadcrumb />
        </>
      )
    }
    render(
      <MemoryRouter initialEntries={['/learn/examples/123']}>
        <Navigation />
      </MemoryRouter>
    )

    fireEvent.click(screen.getByRole('link', { name: 'Open Runs' }))
    let trail = within(screen.getByRole('navigation', { name: 'common.breadcrumb' }))
    expect(trail.getByRole('link', { name: 'nav.ops' })).toHaveAttribute('href', '/operate')
    expect(trail.getByText('durable.title')).toBeInTheDocument()
    expect(trail.queryByRole('link', { name: 'durable.title' })).not.toBeInTheDocument()
    expect(trail.queryByText('nav.learn.exampleDetail')).not.toBeInTheDocument()

    fireEvent.click(screen.getByRole('button', { name: 'Back' }))
    trail = within(screen.getByRole('navigation', { name: 'common.breadcrumb' }))
    expect(trail.getByText('nav.learn.exampleDetail')).toBeInTheDocument()
    expect(trail.queryByText('durable.title')).not.toBeInTheDocument()
  })
})
