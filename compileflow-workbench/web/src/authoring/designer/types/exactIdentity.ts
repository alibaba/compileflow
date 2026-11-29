const PROHIBITED_IDENTITY_CHARACTER = /[\p{Cc}\p{Cf}\p{Cs}]/u
const BOUNDARY_SEPARATOR = /^\p{Z}|\p{Z}$/u

export function isExactIdentity(value: string, maximumCodePoints = 2_147_483_647): boolean {
  if (value.length === 0 || BOUNDARY_SEPARATOR.test(value)) return false

  let codePoints = 0
  for (const character of value) {
    codePoints += 1
    if (codePoints > maximumCodePoints || PROHIBITED_IDENTITY_CHARACTER.test(character)) {
      return false
    }
  }
  return true
}
