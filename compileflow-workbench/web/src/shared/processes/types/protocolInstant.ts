/** XML dateTime / Java Instant spelling; preserve the authored timestamp and precision. */
export function isValidProtocolInstant(
  deadlineAt: string,
  options: { wholeMilliseconds?: boolean } = {}
): boolean {
  const match =
    /^(-(?:\d{4}|[1-9]\d{4,9})|\d{4})(-\d{2}-\d{2})T\d{2}:\d{2}:\d{2}(?:\.(\d{1,9}))?(?:Z|[+-](\d{2}):(\d{2}))$/.exec(
      deadlineAt
    )
  if (!match) return false
  const [, yearText, date, fraction = '', offsetHours = '0', offsetMinutes = '0'] = match
  const year = Number(yearText)
  // Gregorian dates repeat every 400 years. Validate a Date-compatible year without
  // changing the authored text or restricting valid negative years to the Date range.
  const calendarYear = String(2000 + (((year % 400) + 400) % 400))
  const calendarDate = calendarYear + date
  const instant = Date.parse(calendarYear + deadlineAt.slice(yearText.length))
  return (
    year !== 0 &&
    isWithinJavaInstantRange(year, instant) &&
    Number.isFinite(instant) &&
    (!deadlineAt.includes('T24:') || !/[1-9]/.test(fraction)) &&
    new Date(`${calendarDate}T00:00:00Z`).toISOString().slice(0, 10) === calendarDate &&
    Number(offsetHours) * 60 + Number(offsetMinutes) <= 14 * 60 &&
    (!options.wholeMilliseconds || !/[1-9]/.test(fraction.slice(3)))
  )
}

function isWithinJavaInstantRange(year: number, calendarInstant: number): boolean {
  // An offset or 24:00 can carry the preceding local year into Instant.MIN.
  return (
    year >= -1_000_000_001 &&
    (year !== -1_000_000_001 || calendarInstant >= Date.UTC(2400, 0, 1)) &&
    (year !== -1_000_000_000 || calendarInstant >= Date.UTC(2000, 0, 1))
  )
}
