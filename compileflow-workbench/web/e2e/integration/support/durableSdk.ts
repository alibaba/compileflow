import { execFile } from 'node:child_process'
import { access, mkdtemp, rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { promisify } from 'node:util'

import { workbenchServerJar } from '../../../playwright.shared.config'

const execute = promisify(execFile)

function jdkTool(name: 'jar' | 'java'): string {
  return process.env.JAVA_HOME ? join(process.env.JAVA_HOME, 'bin', name) : name
}

export async function completeWaitWithBundledSdk(runId: string): Promise<unknown> {
  const bundle = resolve(workbenchServerJar('all-in-one'))
  try {
    await access(bundle)
  } catch {
    throw new Error(
      `Bundled Workbench JAR is required: ${bundle}. Run pnpm verify:delivery --assembly-only first.`
    )
  }
  const directory = await mkdtemp(join(tmpdir(), 'workbench-durable-sdk-'))
  try {
    const { stdout: listing } = await execute(jdkTool('jar'), ['--list', '--file', bundle], {
      timeout: 30_000,
      maxBuffer: 2 * 1024 * 1024,
    })
    const dependencies = listing
      .split(/\r?\n/)
      .filter((entry) => entry.startsWith('BOOT-INF/lib/') && entry.endsWith('.jar'))
    if (
      dependencies.length === 0 ||
      new Set(dependencies).size !== dependencies.length ||
      dependencies.some((entry) => !/^BOOT-INF\/lib\/[A-Za-z0-9][A-Za-z0-9._+-]*\.jar$/.test(entry))
    ) {
      throw new Error('Bundled Workbench JAR must contain safe, unique nested dependency JARs')
    }
    await execute(jdkTool('jar'), ['--extract', '--file', bundle, ...dependencies], {
      cwd: directory,
      timeout: 30_000,
      maxBuffer: 1024 * 1024,
    })
    const helper = fileURLToPath(new URL('./CompleteWaitEvidence.java', import.meta.url))
    const { stdout } = await execute(
      jdkTool('java'),
      ['-cp', join(directory, 'BOOT-INF', 'lib', '*'), helper, runId],
      {
        timeout: 60_000,
        maxBuffer: 1024 * 1024,
      }
    )
    const receipt = stdout.trim().split(/\r?\n/).at(-1)
    if (!receipt) throw new Error('Backend SDK did not return a completion receipt')
    return JSON.parse(receipt) as unknown
  } finally {
    await rm(directory, { recursive: true, force: true })
  }
}
