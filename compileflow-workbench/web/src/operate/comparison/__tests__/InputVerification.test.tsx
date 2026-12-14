import { createHash, webcrypto } from 'node:crypto'

import { act, fireEvent, screen, waitFor } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import i18n from '@/shared/i18n'
import { renderWithAntd } from '@/test/renderWithAntd'

import { InputVerification } from '../InputVerification'

import { threshold } from './threshold'

const rules = '{"name":"金卡"}\r\n'
const cases = '[{}]\n'
const hash = (text: string) => createHash('sha256').update(text).digest('hex')
const file = (text: string) => new File([text], 'private-source.json')
const fixture = () => {
  const report = threshold()
  report.contract.sha256 = hash(rules)
  report.casesSha256 = hash(cases)
  return report
}
function select(label: string, input: Partial<File>) {
  fireEvent.change(screen.getByLabelText(label), { target: { files: [input] } })
}

describe('local comparison input verification', () => {
  beforeEach(() => {
    vi.stubGlobal('isSecureContext', true)
    vi.stubGlobal('crypto', webcrypto)
  })
  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it('checks raw bytes for each input independently and keeps the files local', async () => {
    const fetch = vi.fn()
    vi.stubGlobal('fetch', fetch)
    renderWithAntd(<InputVerification report={fixture()} />)
    expect(screen.getAllByRole('button')[0]).toHaveAccessibleName('核对规则文件')
    expect(screen.getAllByText('未核对')).toHaveLength(2)
    expect(screen.getByText(hash(rules))).toBeVisible()
    expect(screen.getByText(hash(cases))).toBeVisible()
    select('核对规则文件', file(rules))
    select('核对用例文件', file(cases))
    await waitFor(() => expect(screen.getAllByText('摘要一致')).toHaveLength(2))
    select('核对规则文件', file(rules.replace('\r\n', '\n')))
    expect(await screen.findByText('摘要不一致')).toBeVisible()
    expect(screen.getByText('摘要一致')).toBeVisible()
    expect(screen.queryByText(/private-source|金卡/)).toBeNull()
    expect(fetch).not.toHaveBeenCalled()
  })

  it('checks only the cases when no rules were supplied and enforces the size boundary', async () => {
    await i18n.changeLanguage('en')
    const text = ' '.repeat(1024 * 1024)
    const report = { ...fixture(), contract: null, casesSha256: hash(text) }
    renderWithAntd(<InputVerification report={report} />)
    expect(screen.getByRole('button')).toHaveAccessibleName('Check cases file')
    select('Check cases file', file(text))
    expect(await screen.findByText('Digest matches')).toBeVisible()
    const read = vi.fn()
    select('Check cases file', { size: text.length + 1, arrayBuffer: read })
    expect(screen.getByText('File exceeds 1 MiB')).toBeVisible()
    expect(screen.queryByText('Digest matches')).toBeNull()
    expect(read).not.toHaveBeenCalled()
  })

  it('discards a late digest after a new selection and resets on a different expected digest', async () => {
    let finish!: (value: ArrayBuffer) => void
    const pending = new Promise<ArrayBuffer>((resolve) => {
      finish = resolve
    })
    const digest = vi.fn().mockReturnValueOnce(pending).mockRejectedValueOnce(new Error('private'))
    vi.stubGlobal('crypto', { subtle: { digest } })
    const report = fixture()
    const { rerender } = renderWithAntd(<InputVerification report={report} />)
    select('核对规则文件', file(rules))
    await waitFor(() => expect(digest).toHaveBeenCalledOnce())
    expect(screen.getByText('正在核对…')).toBeVisible()
    select('核对规则文件', file('replacement'))
    expect(await screen.findByText('无法核对，请重新选择文件。')).toBeVisible()
    await act(async () => finish(Uint8Array.from(Buffer.from(hash(rules), 'hex')).buffer))
    expect(screen.queryByText('摘要一致')).toBeNull()
    expect(screen.queryByText(/private/)).toBeNull()
    const updated = fixture()
    updated.contract.sha256 = 'a'.repeat(64)
    rerender(<InputVerification report={updated} />)
    expect(screen.getAllByText('未核对')).toHaveLength(2)
  })

  it('ignores stale read errors and clears a previous match on a failed read', async () => {
    let reject!: (error: Error) => void
    const pending = new Promise<ArrayBuffer>((_, fail) => {
      reject = fail
    })
    renderWithAntd(<InputVerification report={fixture()} />)
    select('核对用例文件', { size: 1, arrayBuffer: () => pending })
    select('核对用例文件', file(cases))
    expect(await screen.findByText('摘要一致')).toBeVisible()
    await act(async () => reject(new Error('private')))
    expect(screen.getByText('摘要一致')).toBeVisible()
    select('核对用例文件', { size: 1, arrayBuffer: async () => new ArrayBuffer(0) })
    expect(await screen.findByText('无法核对，请重新选择文件。')).toBeVisible()
    expect(screen.queryByText('摘要一致')).toBeNull()
  })

  it.each([false, true])(
    'retains digests without an available secure API (secure=%s)',
    (secure) => {
      vi.stubGlobal('isSecureContext', secure)
      if (secure) vi.stubGlobal('crypto', {})
      renderWithAntd(<InputVerification report={fixture()} />)
      expect(screen.getByText(/HTTPS.*localhost/)).toBeVisible()
      expect(screen.getByText(hash(cases))).toBeVisible()
      expect(screen.getByText(hash(rules))).toBeVisible()
      expect(screen.queryByRole('button')).toBeNull()
      expect(screen.queryByText('摘要一致')).toBeNull()
    }
  )
})
