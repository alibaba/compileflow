import { execFile } from 'node:child_process'
import { copyFile, mkdir, readFile, writeFile } from 'node:fs/promises'
import { basename } from 'node:path'
import { fileURLToPath } from 'node:url'
import { promisify } from 'node:util'

import { expect, type Page, type TestInfo } from '@playwright/test'

export const verifyWithJava = process.env.COMPILEFLOW_VERIFY_DESIGNER_JAVA === '1'
const verifier = fileURLToPath(
  new URL('../../../scripts/verify_designer_exports.py', import.meta.url)
)

// Only the repository verifier interprets the copied command. Never execute clipboard text.
export async function readBackCases(
  page: Page,
  info: TestInfo,
  command: string,
  cases: string,
  stage: 'original' | 'previous' | 'updated',
  staleReport?: string
) {
  const dialog = page.getByRole('dialog')
  const directory = stage === 'original' ? [] : ['reimport']
  const path = (name: string) => info.outputPath(...directory, name)
  const mismatch = stage === 'previous'
  const output = cases + '.xml'
  expect(command).toMatch(/^\.\/cf test (?:TBBPM|BPMN) /)
  const expected = command + ' --junit --bind-inputs > "$HOME/Downloads/' + output + '"'
  const save = dialog.getByRole('checkbox', { name: /保存并回读报告|Save and import report/ })
  await save.check()
  await dialog.getByRole('button', { name: /复制报告命令|Copy report command/ }).click()
  await expect.poll(() => page.evaluate(() => navigator.clipboard.readText())).toBe(expected)
  const source = path(stage + '-report.txt')
  await writeFile(source, await page.evaluate(() => navigator.clipboard.readText()))
  const upload = async (report: string) => {
    const [picker] = await Promise.all([
      page.waitForEvent('filechooser'),
      dialog.getByRole('button', { name: /导入测试报告|Import test report/ }).click(),
    ])
    await picker.setFiles(report)
  }
  if (staleReport) {
    await upload(staleReport)
    await expect(
      dialog.getByText(mismatch ? /报告与当前流程 XML 不匹配/ : /报告与当前用例不匹配/)
    ).toBeVisible()
    await expect(dialog.getByText(/^通过 \d+ \/ 2$/)).toHaveCount(0)
  }
  await promisify(execFile)(
    'python3',
    ['-B', verifier, '--report-command', source, ...(mismatch ? ['--expect-mismatch'] : [])],
    { timeout: 240_000 }
  )
  await upload(path(output))
  const summary = dialog.getByText(mismatch ? /^通过 1 \/ 2$/ : /^(通过|Passed) 2 \/ 2$/)
  await expect(summary).toBeVisible()
  const rows = dialog.getByRole('listitem')
  await expect(rows).toHaveCount(2)
  await expect(rows.first()).toContainText(/编译模式 · 通过|Compiled · Passed/)
  await expect(rows.first()).toContainText(/解释模式 · 通过|Interpreted · Passed/)
  if (mismatch) {
    await dialog.getByRole('checkbox', { name: '只看未通过' }).check()
    await expect(rows).toHaveCount(1)
    await expect(rows.first()).toContainText('default')
    await expect(rows.first()).toContainText('编译模式 · 输出不符')
    await expect(rows.first()).toContainText('解释模式 · 输出不符')
  } else {
    await expect(rows.last()).toContainText(/解释模式 · 通过|Interpreted · Passed/)
  }
  await expect(
    dialog.locator('.ant-modal-body').evaluate((el) => el.scrollWidth <= el.clientWidth)
  ).resolves.toBe(true)
  await expect(summary).toBeInViewport()
  await expect(rows.first()).toBeInViewport()
  await expect(dialog.getByText(/不能重名/)).toHaveCount(0)
  await page.screenshot({ path: path(stage + '-results.png') })
}

// The same JSON saved with CRLF is a different file. Bind a real report to those exact
// bytes and verify it can be reopened in a fresh dialog without downloading or running again.
export async function reopenSavedReport(
  page: Page,
  info: TestInfo,
  xml: string,
  oldReport: string,
  correctedReport: string
) {
  const cases = basename(oldReport, '.xml')
  const path = (name: string) => info.outputPath('review', name)
  const input = (name: string) => info.outputPath('reimport', name)
  const source = 'previous-report.txt'
  await mkdir(info.outputPath('review'), { recursive: true })
  await copyFile(input(xml), path(xml))
  await copyFile(input(source), path(source))
  const original = await readFile(input(cases), 'utf8')
  const saved = original.replace(/\n/g, '\r\n')
  expect(saved).not.toEqual(original)
  await writeFile(path(cases), saved)
  await promisify(execFile)(
    'python3',
    ['-B', verifier, '--report-command', path(source), '--expect-mismatch'],
    { timeout: 240_000 }
  )
  const dialog = page.getByRole('dialog')
  const downloads: string[] = []
  page.on('download', (file) => downloads.push(file.suggestedFilename()))
  await page.keyboard.press('Escape')
  await expect(dialog).toBeHidden()
  await page.getByRole('button', { name: '本地 Java' }).click()
  await dialog.getByRole('button', { name: '核对已有报告' }).click()
  await page.setViewportSize({ width: 390, height: 844 })
  const select = async (name: string, file: string) => {
    const [picker] = await Promise.all([
      page.waitForEvent('filechooser'),
      dialog.getByRole('button', { name }).click(),
    ])
    await picker.setFiles(file)
  }
  await select('选择原用例文件', path(cases))
  await select('导入测试报告', oldReport)
  await expect(dialog.getByText(/报告与当前用例不匹配/)).toBeVisible()
  await expect(dialog.getByText(/^通过 \d+ \/ 2$/)).toHaveCount(0)
  await select('导入测试报告', path(cases + '.xml'))
  const summary = dialog.getByText(/^通过 1 \/ 2$/)
  await expect(summary).toBeInViewport()
  await dialog.getByRole('checkbox', { name: '只看未通过' }).check()
  await expect(dialog.getByText(/Welcome, World/)).toHaveCount(0)
  await dialog.getByRole('button', { name: '核对输入与预期' }).click()
  const detail = dialog.getByRole('region', { name: 'default' })
  await expect(detail).toBeInViewport()
  await expect(detail.locator('pre')).toHaveText(['{}', '{"message":"Welcome, World"}'])
  await expect(detail).toContainText('报告不包含实际输出')
  await expect(
    dialog.locator('.ant-modal-body').evaluate((el) => el.scrollWidth <= el.clientWidth)
  ).resolves.toBe(true)
  await page.screenshot({ path: path('review-mobile.png') })
  await detail.getByRole('button', { name: /关\s*闭/ }).click()
  await expect(detail).toHaveCount(0)
  await expect(summary).toBeInViewport()
  await expect(dialog.getByRole('listitem')).toHaveCount(1)
  // Recreate the correction tested earlier. Only its bound report should be accepted.
  await dialog
    .getByRole('listitem')
    .getByRole('button', { name: /编\s*辑/ })
    .click()
  await expect(summary).toHaveCount(0)
  await dialog
    .getByRole('textbox', { name: /完整预期输出/ })
    .fill('{"message":"Welcome, CompileFlow"}')
  await dialog.getByRole('button', { name: '确认预期并更新' }).click()
  await select('导入测试报告', path(cases + '.xml'))
  await expect(dialog.getByText(/报告与当前用例不匹配/)).toBeVisible()
  await select('导入测试报告', correctedReport)
  await expect(dialog.getByText(/^通过 2 \/ 2$/)).toBeInViewport()
  await expect(dialog.getByRole('button', { name: '核对输入与预期' })).toHaveCount(0)
  await page.screenshot({ path: path('review-corrected.png') })
  expect(downloads).toEqual([])
}
