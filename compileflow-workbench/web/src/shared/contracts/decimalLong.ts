import { z } from 'zod'

const MIN_LONG = -(1n << 63n)
const MAX_LONG = (1n << 63n) - 1n

/** Exact signed 64-bit identity text with the lower bound of its owning field. */
export function decimalLongSchema(minimum: bigint) {
  return z.string().refine(
    (value) => {
      if (value.length === 0 || value.length > 20) return false
      try {
        const parsed = BigInt(value)
        return (
          parsed.toString() === value &&
          parsed >= MIN_LONG &&
          parsed >= minimum &&
          parsed <= MAX_LONG
        )
      } catch {
        return false
      }
    },
    { message: `Expected a canonical decimal integer between ${minimum} and ${MAX_LONG}` }
  )
}
