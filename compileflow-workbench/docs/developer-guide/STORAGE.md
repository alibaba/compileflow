# Workbench Storage

Build saves local drafts, snapshots, and templates in the browser's IndexedDB database through Dexie. These records support editing in the current browser. Published versions and Server-managed drafts are stored separately by `compileflow-workbench-server`.

## Storage Contract

The `processStorage` singleton provides these operations:

- Process creation, revision-checked save/delete, load, list, and recent-process queries.
- Snapshot save and list.
- Template save, list, and lookup.
- Available-name suggestion for new processes.
- Consistent full-data reads for export.

Name suggestions provide a convenient default label but do not reserve a unique name. A process is identified by its
stable `id`, not its display name. Its process `code` and format `type` are immutable for that ID.

## Consistency Rules

### Saving and deleting a draft

Each stored process has an opaque local `revision`. Creation assigns a fresh token. Saving requires the current token and assigns a new one in the same transaction.

Suppose two editor tabs load the same revision. The first save succeeds and changes the revision; the second save is rejected. The designer keeps the second tab's edits and stops retrying. The user can export that XML, save a separate local recovery copy, or reload the saved draft.

Updating a process preserves its original `createdAt`. If the save requests a snapshot, the update and snapshot commit together. Deleting a process also requires its current revision and deletes its snapshots in the same transaction. A stale save cannot recreate a deleted process.

Undo and redo change editor content. They do not restore an old storage revision or resolve a save conflict. Local drafts and Server drafts use different revision tokens, and neither store accepts the other's tokens.

### Keeping snapshots

A snapshot must have a parent process. Its ID is immutable: saving identical content under the same ID is idempotent, while conflicting content is rejected.

Each process retains at most 100 snapshots. The storage implementation considers snapshots from newest to oldest, using creation time and ID for deterministic ordering. Within a run of identical definitions, it preserves existing snapshot IDs and new snapshots with a change log or tag, subject to the retention limit. If none has those properties, it keeps the newest automatic snapshot. A different definition between two identical ones separates their histories.

Draft changes and their snapshots commit in one transaction. Storage errors reach the caller; the implementation does not silently switch to memory or `localStorage`.

## Import And Export

Exports contain:

- Format and Workbench version metadata.
- Processes without local revision tokens.
- Snapshots.
- Templates.

The export format requires integer `formatVersion: 1`; `workbenchVersion` independently records the application build
that produced the file. The format uses `processes` and `processId`; other format versions are rejected.
Recent processes are derived from `updatedAt` and are not serialized as separate state.

Import requires explicit `processes`, `snapshots`, and `templates` arrays, including `[]` for an empty collection.
It accepts `unknown` input and validates the complete document with a strict Zod schema before writing.
Missing collections, unknown properties, malformed records, and unsupported format versions are rejected.

Import adds new records and reports success/skipped/failed counts. An existing process ID is skipped only when its code
and type match; a conflicting identity fails, and its imported snapshots cannot be attached to that draft. Existing
template IDs are skipped. Conflicting process identities within the incoming export are rejected before any write.
For each process, import merges its stored and incoming snapshots in one transaction using the snapshot identity and retention rules above. Conflicting IDs and parent references count as failures; duplicates and entries excluded by retention count as skipped. A storage failure rolls back that process's snapshot group and counts the group as failed. Independent process, snapshot-group, and template imports can still succeed; the entire workspace import is not one atomic transaction.
New processes receive fresh local revisions. Existing processes retain their content and revision; importing matching
snapshot history does not change the draft revision.

## Implementation

| Concern                | Source                                                                                                                |
| ---------------------- | --------------------------------------------------------------------------------------------------------------------- |
| Database schema        | [`processDatabase.ts`](../../web/src/authoring/designer/api/processDatabase.ts)                                       |
| Storage implementation | [`processStorage.indexeddb.ts`](../../web/src/authoring/designer/api/processStorage.indexeddb.ts)                     |
| Import/export boundary | [`processStorage.ts`](../../web/src/authoring/designer/api/processStorage.ts)                                         |
| Stored types           | [`processStorageTypes.ts`](../../web/src/authoring/designer/api/processStorageTypes.ts)                               |
| Integration tests      | [`processStorage.indexeddb.test.ts`](../../web/src/authoring/designer/api/__tests__/processStorage.indexeddb.test.ts) |

Application code calls `processStorage`. Keep Dexie queries in the storage implementation so components use the same validation and transaction rules.

## Schema

The database is named `CompileFlowWorkbenchProcesses` and has three stores:

| Store       | Primary key | Indexed queries                           |
| ----------- | ----------- | ----------------------------------------- |
| `processes` | `id`        | `type`, `updatedAt`, and type/update time |
| `snapshots` | `id`        | Parent `processId`                        |
| `templates` | `id`        | Template ID                               |

The version-1 schema indexes fields used for lookups and ordering. Tag and category filters run on the selected records.
New drafts receive revisions through the storage API. Reopening the database preserves their content and revision tokens.

## Testing

IndexedDB tests run in Vitest with `fake-indexeddb`. Run these commands from `compileflow-workbench/`:

```bash
pnpm --filter @compileflow/workbench-web test
pnpm --filter @compileflow/workbench-web type-check
pnpm --filter @compileflow/workbench-web lint
```

When changing persistence behavior, add a test for both the successful path and the invariant or rollback condition that
could corrupt data. [`processStorage.cas.test.ts`](../../web/src/authoring/designer/api/__tests__/processStorage.cas.test.ts)
covers concurrent writes, stale deletion, deleted-process recreation, and merge import revision ownership;
[`editorLocalConflict.test.ts`](../../web/src/authoring/designer/store/__tests__/editorLocalConflict.test.ts)
covers revision ownership through undo/redo and explicit conflict recovery.
