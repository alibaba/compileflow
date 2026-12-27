# TBBPM Designer Developer Guide

This guide covers the CompileFlow Workbench TBBPM editor, including validation, persistence, and extension points.

## Scope

The TBBPM designer is the Workbench editor for CompileFlow's TBBPM XML format. It provides:

- Drag-and-drop node creation on an X6 canvas.
- Node and edge property editing.
- XML import and export.
- Local workspace persistence through IndexedDB.
- Undo, redo, copy, paste, search, validation, and canvas zoom controls.

The designer is part of Build. Draft preview uses the loopback development mock or
`compileflow-workbench-server`; Operate handles published execution.

## Code Entry Points

| Area                  | Path                                                             |
| --------------------- | ---------------------------------------------------------------- |
| Designer shell        | `web/src/authoring/designer/components/TbbpmDesigner.tsx`        |
| Canvas adapter        | `web/src/authoring/designer/components/TbbpmCanvas.tsx`          |
| Palette               | `web/src/authoring/designer/components/TbbpmNodePalette.tsx`     |
| Property panel        | `web/src/authoring/designer/components/TbbpmPropertiesPanel.tsx` |
| Node types            | `web/src/shared/processes/types/tbbpm.ts`                        |
| XML codec             | `web/src/shared/processes/serialization/tbbpmXmlCodec.ts`        |
| Validation entry      | `web/src/authoring/designer/validation/TbbpmValidator.ts`        |
| Validation strategies | `web/src/authoring/designer/validation/strategies/`              |
| Shared designer state | `web/src/authoring/designer/store/`                              |

## Supported Node Types

The supported TBBPM node types are defined by `TbbpmNodeType`:

| Category     | Types                                             |
| ------------ | ------------------------------------------------- |
| Flow control | `start`, `end`                                    |
| Tasks        | `autoTask`, `waitTask`, `timerTask`, `scriptTask` |
| Gateways     | `exclusive`, `parallel`, `inclusive`              |
| Subprocess   | `subBpm`, `bpmCall`                               |
| Loop         | `while`, `foreach`                                |
| Loop control | `break`, `continue`                               |
| Annotation   | `note`                                            |

An `autoTask` stores a `class` or `bean` action. A `scriptTask` stores a `script` action with its language and source in `code`. Java source selects `language="java"`. Workbench Server also includes `qlexpress` and `mvel`. The browser simulator is a separate interpreter, not an implementation of those script engines.

When adding a node type, update the type definition, palette registration, X6 node registration, property configuration,
XML parser/writer, validation strategy, i18n labels, and focused tests together.

## State And Persistence

Workbench uses Redux Toolkit for shared designer state. The editor state lives under
`web/src/authoring/designer/store/`, while flow persistence uses IndexedDB through the storage APIs in
`web/src/authoring/designer/api/`.

When a draft is opened from Operate, the editor keeps its Server process code and revision, then saves through the
process API with `expectedRevision`. That save does not create an IndexedDB copy or publish a Version.

Update the editor model when the user changes the canvas or properties, then generate XML from that model. Do not edit XML strings directly in UI components. Keep unapplied XML in its own buffer. If canvas edits make that buffer stale, reject ordinary apply and save; require the author to choose which version to keep.

## Validation

Validation is split by responsibility:

- `TbbpmValidator` checks TBBPM-specific structure, node rules, and connection rules.
- `ProcessTopologyValidator` handles shared graph topology checks.
- Node-level rules are implemented under
  `web/src/authoring/designer/validation/strategies/`.
- User-facing validation text should come from i18n keys, not hard-coded component strings.

Validation issues use `code`, `severity`, `category`, and optional `params`. New rules should include tests that assert
codes and severities rather than translated text.

## Expression Safety

Designer simulation uses `web/src/authoring/designer/simulation/safeExpressionEvaluator.ts`, an allowlisted interpreter that does not execute user-provided JavaScript. Edge and breakpoint conditions use a small Java condition subset with declared variable types; unsupported or ambiguous operations fail rather than falling back to JavaScript coercion. Script preview accepts a limited set of Java return expressions and QLExpress scalar expressions. It reads mapped inputs by name and writes only through a declared output mapping. Assignments and unsupported script features stop the simulation. Initial values are restricted to declared `param` variables. An unmapped service visit can finish with `traced`, which lists skipped calls and assumes success for path selection. An input or output mapping stops simulation at the service. Use the appropriate engine's preflight and trusted Server preview to verify real behavior.

Do not use `eval`, `new Function`, dynamic import, or DOM/global-object access for client-side simulation. If
the expression builder gains new operators or functions, extend the interpreter and its unit tests in the same change.

## Keyboard Shortcuts

The shortcut dialog is generated from
`web/src/authoring/designer/components/keyboardShortcutsData.ts`. Change that source when adding a binding, and verify
the dialog and behavior on the supported platforms. The [designer user guide](../user-guide/BPMN_DESIGNER_USER_GUIDE.md#keyboard-shortcuts)
summarizes the shared editing shortcuts.

## Development Commands

Run commands from `compileflow-workbench/`.

```bash
pnpm install --frozen-lockfile
pnpm --filter @compileflow/workbench-web dev
pnpm type-check
pnpm --filter @compileflow/workbench-web test
pnpm --filter @compileflow/workbench-web test:e2e:smoke
```

For the Workbench delivery gate, use:

```bash
pnpm verify:delivery
```

Production deployment is documented in [`../../DEPLOYMENT.md`](../../DEPLOYMENT.md).

Use pnpm for this workspace; do not add npm or yarn lockfiles. Examples and screenshots should show the current `/build` workflow.
