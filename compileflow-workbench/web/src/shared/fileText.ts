/** Reads UTF-8 without replacing malformed bytes with valid Unicode characters. */
export async function readUtf8File(file: Pick<Blob, 'arrayBuffer'>): Promise<string> {
  const bytes = await file.arrayBuffer()
  try {
    return new TextDecoder('utf-8', { fatal: true }).decode(bytes)
  } catch {
    throw new Error('Imported file must contain valid UTF-8 text')
  }
}
