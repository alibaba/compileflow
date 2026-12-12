import type { EditorProps } from '@monaco-editor/react'
import type { ComponentType } from 'react'

type LoadedEditor = ComponentType<EditorProps>

let loadedEditor: LoadedEditor | undefined
let loadingEditor: Promise<LoadedEditor> | undefined

export function getLoadedMonacoEditor(): LoadedEditor | undefined {
  return loadedEditor
}

export function loadMonacoEditor(): Promise<LoadedEditor> {
  loadingEditor ??= Promise.all([
    import('./configureMonacoLocal'),
    import('@monaco-editor/react'),
  ]).then(async ([{ configureMonacoLocal }, editorModule]) => {
    configureMonacoLocal()
    await editorModule.loader.init()
    loadedEditor = editorModule.default || editorModule.Editor
    return loadedEditor
  })
  return loadingEditor
}

/** Start loading only when a user indicates intent to open a code view. */
export function preloadMonacoEditor(): void {
  // Loading is optional; the editor surface reports failure and remains usable.
  void loadMonacoEditor().catch(() => undefined)
}
