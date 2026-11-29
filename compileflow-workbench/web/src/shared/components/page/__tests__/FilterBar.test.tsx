import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it, vi } from 'vitest'

import { FilterBar } from '../FilterBar'

describe('FilterBar keyboard actions', () => {
  it.each(['{Enter}', ' '])('clears filters with %j', async (key) => {
    const user = userEvent.setup()
    const onClearAll = vi.fn()
    const onSubmit = vi.fn((event) => event.preventDefault())
    render(
      <form onSubmit={onSubmit}>
        <FilterBar
          activeFilters={[{ key: 'status', label: 'Published' }]}
          onClearAll={onClearAll}
          clearLabel="Clear filters"
        >
          <input aria-label="Search" />
        </FilterBar>
      </form>
    )

    await user.tab()
    expect(screen.getByRole('textbox', { name: 'Search' })).toHaveFocus()
    await user.tab()
    expect(screen.getByRole('button', { name: 'Clear filters' })).toHaveFocus()
    await user.keyboard(key)

    expect(onClearAll).toHaveBeenCalledOnce()
    expect(onSubmit).not.toHaveBeenCalled()
  })
})
