/** Preserve all results, but never mount more than one page. */
export function paginateResults<T>(items: readonly T[], requestedPage: number, pageSize: number) {
  const pages = Math.max(1, Math.ceil(items.length / pageSize))
  const page = Math.max(0, Math.min(requestedPage, pages - 1))
  const start = page * pageSize
  return {
    page,
    pages,
    start: items.length ? start + 1 : 0,
    end: Math.min(start + pageSize, items.length),
    items: items.slice(start, start + pageSize),
  }
}
