import { expect, test, type Page } from '@playwright/test'

type DraftIdentity = { id: string; revision: string }

const storageModule = '/src/authoring/designer/api/processStorage.ts'
const editorModule = '/src/authoring/designer/store/editorSlice.ts'
const storeModule = '/src/app/store.ts'

async function storedNameAndRevision(page: Page, id: string) {
  return page.evaluate(
    async ({ storageModule, id }): Promise<{ name: string; revision: string }> => {
      const { processStorage } = await import(storageModule)
      const { name, revision } = await processStorage.loadProcess(id)
      return { name, revision }
    },
    { storageModule, id }
  )
}

test('leaving a renamed draft discards or saves the edit according to the chosen action', async ({
  page,
}) => {
  await page.goto('/build/designer?modelType=tbbpm')
  await expect(page).toHaveURL(/processId=/)
  await expect(page.locator('.x6-graph')).toBeVisible()
  const id = new URL(page.url()).searchParams.get('processId')!
  const original = await storedNameAndRevision(page, id)
  const title = page.getByRole('button', { name: '重命名流程' })
  const input = page.getByRole('searchbox', { name: '重命名流程' })
  const back = page.getByRole('button', { name: '返回构建' })
  const dialog = page.getByRole('dialog')
  await page.clock.install()

  await title.click()
  await input.fill('放弃的名称')
  await input.press('Enter')
  await expect(title).toContainText('放弃的名称')
  await back.click()
  await expect(dialog).toBeVisible()
  await page.clock.fastForward(31_000)
  expect(await storedNameAndRevision(page, id)).toEqual(original)
  await dialog.getByRole('button', { name: '直接离开' }).click()

  await expect(page).toHaveURL(/\/build$/)
  const row = page.locator('li').filter({ hasText: original.name })
  await row.getByRole('button', { name: '打开' }).click()
  await expect(title).toContainText(original.name)
  await page.clock.fastForward(31_000)
  expect(await storedNameAndRevision(page, id)).toEqual(original)
  await page.reload()
  await expect(title).toContainText(original.name)

  await title.click()
  await input.fill('保存的名称')
  await input.press('Enter')
  await back.click()
  await dialog.getByRole('button', { name: /取\s*消/ }).click()
  await expect(title).toContainText('保存的名称')
  expect(await storedNameAndRevision(page, id)).toEqual(original)
  await back.click()
  await dialog.getByRole('button', { name: '保存并离开' }).click()
  await expect(page).toHaveURL(/\/build$/)
  const saved = await storedNameAndRevision(page, id)
  expect(saved.name).toBe('保存的名称')
  expect(saved.revision).not.toBe(original.revision)
  await page
    .locator('li')
    .filter({ hasText: saved.name })
    .getByRole('button', { name: '打开' })
    .click()
  await expect(title).toContainText(saved.name)
})

test('two isolated pages sharing IndexedDB reject stale updates, stale deletes and resurrection', async ({
  page,
  context,
}) => {
  const second = await context.newPage()
  await Promise.all([page.goto('/build'), second.goto('/build')])
  const original: DraftIdentity = await page.evaluate(async (modulePath) => {
    const { processStorage } = await import(modulePath)
    return processStorage.createProcess({
      id: 'cas-browser',
      code: 'cas-browser',
      name: 'Original',
      type: 'TBBPM',
      definition: '<bpm code="cas-browser"/>',
      createdAt: 1,
      updatedAt: 1,
    })
  }, storageModule)
  const stale: DraftIdentity = await second.evaluate(
    async ({ modulePath, id }) => (await import(modulePath)).processStorage.loadProcess(id),
    { modulePath: storageModule, id: original.id }
  )
  const results = await Promise.all(
    [page, second].map((tab, index) =>
      tab.evaluate(
        async ({ modulePath, draft, index }) => {
          const { processStorage } = await import(modulePath)
          try {
            const value = await processStorage.saveProcess(
              {
                ...draft,
                name: `Tab ${index}`,
                definition: `<bpm code="cas-browser" name="Tab ${index}"/>`,
              },
              { id: `snapshot-${index}`, createdAt: 2 }
            )
            return { saved: true, revision: value.revision as string }
          } catch (error) {
            return { saved: false, conflict: error instanceof Error ? error.name : '' }
          }
        },
        { modulePath: storageModule, draft: original, index }
      )
    )
  )
  expect(results.filter((result) => result.saved)).toHaveLength(1)
  expect(results.find((result) => !result.saved)?.conflict).toBe('LocalProcessConflictError')
  const winner = results.find((result) => result.saved)!
  const evidence = await second.evaluate(
    async ({ modulePath, draft, revision }) => {
      const { processStorage } = await import(modulePath)
      const snapshots = await processStorage.getProcessSnapshots(draft.id)
      let staleDeleteRejected = false
      try {
        await processStorage.deleteProcess(draft.id, draft.revision)
      } catch {
        staleDeleteRejected = true
      }
      await processStorage.deleteProcess(draft.id, revision)
      let resurrectionRejected = false
      try {
        await processStorage.saveProcess(draft)
      } catch {
        resurrectionRejected = true
      }
      return {
        staleDeleteRejected,
        resurrectionRejected,
        snapshots: snapshots.length,
        deleted: (await processStorage.loadProcess(draft.id)) === null,
      }
    },
    { modulePath: storageModule, draft: stale, revision: winner.revision }
  )
  expect(evidence).toEqual({
    staleDeleteRejected: true,
    resurrectionRejected: true,
    snapshots: 1,
    deleted: true,
  })
})

test('a real editor preserves conflicting edits, exports/copies them and reloads latest only explicitly', async ({
  page,
  context,
}) => {
  await page.goto('/build/designer?modelType=tbbpm')
  await expect(page.locator('.x6-graph')).toBeVisible()
  await expect(page).toHaveURL(/processId=/)
  const second = await context.newPage()
  await second.goto(page.url())
  await expect(second.locator('.x6-graph')).toBeVisible()
  await page.evaluate(
    async ({ editorModule, storeModule }) => {
      const [{ store }, actions] = await Promise.all([import(storeModule), import(editorModule)])
      store.dispatch(actions.updateProcessInfo({ name: 'Saved elsewhere' }))
      await store.dispatch(actions.saveProcess()).unwrap()
    },
    { editorModule, storeModule }
  )
  await second.evaluate(
    async ({ editorModule, storeModule }) => {
      const [{ store }, actions] = await Promise.all([import(storeModule), import(editorModule)])
      store.dispatch(actions.updateProcessInfo({ name: 'My preserved edits' }))
      await store.dispatch(actions.saveProcess())
    },
    { editorModule, storeModule }
  )
  await expect(second.getByText('已保留当前编辑，自动保存已暂停')).toBeVisible()
  const download = second.waitForEvent('download')
  await second.getByRole('button', { name: '导出当前编辑' }).click()
  expect((await download).suggestedFilename()).toContain('My preserved edits')
  await second.getByRole('button', { name: '另存本地副本' }).click()
  await expect(
    second.getByText(/已将“My preserved edits（恢复副本）”保存到本地工作区/)
  ).toBeVisible()
  const copied = await second.evaluate(
    async ({ storageModule, storeModule }) => {
      const [{ processStorage }, { store }] = await Promise.all([
        import(storageModule),
        import(storeModule),
      ])
      return {
        names: (await processStorage.listProcesses())
          .map((record: { name: string }) => record.name)
          .sort(),
        name: store.getState().editor.present.currentProcess.name,
        dirty: store.getState().editor.present.isModified,
      }
    },
    { storageModule, storeModule }
  )
  expect(copied).toEqual({
    names: ['My preserved edits（恢复副本）', 'Saved elsewhere'],
    name: 'My preserved edits',
    dirty: true,
  })
  await second.getByRole('button', { name: '加载最新版本' }).click()
  const dialog = second.getByRole('dialog')
  await expect(dialog).toContainText('这将替换当前所有编辑')
  await dialog.getByRole('button', { name: '加载最新版本' }).click()
  await expect(second.getByText('已保留当前编辑，自动保存已暂停')).toHaveCount(0)
  await expect
    .poll(() =>
      second.evaluate(async (modulePath) => {
        const { store } = await import(modulePath)
        return {
          name: store.getState().editor.present.currentProcess.name,
          dirty: store.getState().editor.present.isModified,
        }
      }, storeModule)
    )
    .toEqual({ name: 'Saved elsewhere', dirty: false })
})
