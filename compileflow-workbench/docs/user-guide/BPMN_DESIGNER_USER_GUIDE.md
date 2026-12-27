# BPMN Designer User Guide

Use the BPMN designer to draw, edit, and preview flows supported by CompileFlow. A draft created in Build is saved in the current browser. If you open a draft from Operate, your edits are saved to that draft on the Server.

If Workbench is not running yet, follow the [local deployment guide](../../DEPLOYMENT.md#run-locally).

## Create Or Open A Process

1. Open the Build workspace at `/build`.
2. Create a BPMN process, open a saved process, or start from a template.
3. Workbench opens the designer at `/build/designer`.

For a first draft, connect one start event directly to one end event. This flow needs no application action.
Validate it and fix any reported errors, then save. On a `PROCESS` Server with preview enabled, preview the draft with
`{}` as its input. The preview should report a successful execution. You can then add tasks between the start and end.

## Supported Nodes

| Category    | Nodes                                   |
| ----------- | --------------------------------------- |
| Events      | Start event, end event                  |
| Tasks       | Service task, script task, receive task |
| Gateways    | Exclusive, parallel, inclusive          |
| Composition | Call activity, embedded subprocess      |

The designer supports these ten node types. The engine also supports message and timer `intermediateCatchEvent` nodes, but the designer cannot edit or round-trip either variant. Importing or applying XML containing them reports an error and keeps the current draft. See the complete [designer node profile](../PRODUCT_SURFACES.md#designer-node-profile).
`userTask` is outside both the designer and engine profiles. CompileFlow does not provide task assignment, forms, or approval management.

An embedded subprocess is a smaller flow inside the main flow, with its own start and end events. Its internal connections must stay inside the subprocess. Workbench preserves this nesting in both the canvas and XML. Event subprocesses are unsupported; a receive task inside a subprocess needs Durable execution.

On a service task, choose `class` to create an instance of the declared Java class each time the action runs, or `bean` to call a named object supplied by the host. Both choices use a `cf:action` and a public method.
On a script task, enter the source in the script editor. The designer defaults to `qlexpress`. Workbench Server also supplies `mvel` and the engine's Java executor. Choosing Java writes `scriptFormat="java"` and stores the method body in the BPMN `script` element. Additional languages require a declared executor on the server. Preview executes with the Server's permissions; use only trusted definitions.

Workbench preserves process variables, action and call-activity mappings, message definitions, plain-text documentation,
and diagram layout when you switch between XML and visual editing.

## Editing

- Drag nodes from the palette onto the canvas.
- Connect compatible ports to create sequence flows.
- Select a node or edge to edit its properties.
- Configure conditions on outgoing gateway flows and identify the default path where needed.
- For a gateway imported with an explicit direction, update or clear its direction declaration after changing its connections. The declaration must match the connected graph. Only exclusive gateways support a mixed direction.
- Place a subprocess's nodes inside its container and keep their internal connections within that boundary.
- Use the visual, XML, or split view for the same underlying process.
- Fix validation errors and review warnings before saving or exporting.

XML edits stay in a separate buffer until you apply them or save. If parsing fails, fix the reported error before applying the XML. If you also change the canvas, Workbench will not silently overwrite either set of edits. Choose **Keep canvas and discard XML changes** or explicitly replace the canvas with the XML before saving.

## Save, Snapshots, And Export

Save writes a local draft to this browser's IndexedDB storage. Workbench also keeps local snapshots. Restoring a snapshot replaces the current canvas and any unapplied XML. Copy unapplied XML and export the current draft first. If autosave is enabled, the next autosave can write the restored version to this browser before you save manually.

Importing a backup preserves existing local history. Each draft can hold 100 snapshots. Only the newest eligible snapshots that fit in the remaining slots are added. If the import reports skipped snapshots, keep the original backup.

For a draft opened from Operate, Save updates the Server draft and checks that nobody has replaced the revision you opened. It does not create local snapshots or publish a Version.

Deleting a Server draft also requires the revision you opened. If deletion succeeds, the editor closes without saving pending edits. Export any XML you want to keep before deleting the draft. If deletion fails because the revision has changed, review the latest draft before deciding whether to delete it. Deleting the draft does not remove its published Versions.

Use workspace export to back up local flows, snapshots, and templates in one JSON file. Use BPMN XML export when you need a process definition for the engine. A workspace backup cannot be used as a BPMN definition. XML export preserves unapplied XML exactly, even when it is incomplete or invalid; export does not apply or save the XML.

Browser storage is tied to the site's address, including its protocol and port, and can be cleared by browser policy or user action. Use workspace export when the
local draft must be retained or moved to another device.

## Preview And Published Execution

Preview lets you try the current draft before publishing it. In real mode, Learn and the designer send it to Workbench Server. Mock mode receives simulated responses from the local development gateway and does not execute the Java flow.

For browser simulation, supply only declared `param` fields. For example, if `count` defaults to `7`, use `{}` to keep it or `{"count": null}` to clear it. Remove any `inner` or `return` fields from the initial input.

**Path traced** lists service tasks that the browser skipped. The rest of that path assumes those calls succeeded. Use Server preview to check their actual results. A service with input or output mappings stops simulation before the next branch.

Browser simulation stops at an embedded subprocess. To test its execution, use preview on a Server configured for the appropriate engine. Durable preview creates a persistent Run and needs a separate PREVIEW environment; see the [Durable Workbench guide](../../server/docs/DURABLE_WORKBENCH.md).

To execute a published definition, use Operate and select its Version or Alias. The Server and Java engine perform validation, publication, routing, and execution. These Server records are not copied into your local workspace.

## Keyboard Shortcuts

| Shortcut                                 | Action                      |
| ---------------------------------------- | --------------------------- |
| `Ctrl/Cmd + S`                           | Save                        |
| `Ctrl/Cmd + Z`                           | Undo                        |
| `Ctrl/Cmd + Y` or `Ctrl/Cmd + Shift + Z` | Redo                        |
| `Ctrl/Cmd + C` / `Ctrl/Cmd + V`          | Copy / paste selected nodes |
| `Delete`                                 | Delete selected elements    |
| `Ctrl/Cmd + Plus` / `Ctrl/Cmd + Minus`   | Zoom in / out               |
| `Ctrl/Cmd + 0`                           | Fit canvas                  |
| `Ctrl/Cmd + F`                           | Search                      |
| `Ctrl/Cmd + /`                           | Shortcut help               |

Open the shortcut dialog to check the bindings for your platform. Most designer shortcuts are inactive while typing. Save (`Ctrl/Cmd + S`) also works in text fields and the XML editor. Dialogs and menus handle their own shortcuts.

## Troubleshooting

| Symptom                           | Check                                                                          |
| --------------------------------- | ------------------------------------------------------------------------------ |
| Local draft cannot be saved       | Browser IndexedDB availability and the displayed storage error                 |
| Server draft cannot be saved      | Check the response error; follow the revision-conflict steps below for `409`   |
| XML cannot be imported            | Required `definitions`/`process` elements and the first reported XML error     |
| A connection is rejected          | Source/target node compatibility and duplicate or self-loop rules              |
| A flow validates but does not run | Whether the Java engine supports its nodes and can find the configured actions |
| Real execution is unavailable     | Connection to Workbench Server in real mode and the Server's health            |

### Save conflict on a Server draft

A `409` revision conflict means the Server draft changed after you opened it. Preserve your current XML before
reloading. Open the latest Server draft, compare it with your saved edits, then reapply the changes you want to keep
and save again. Retrying the old revision does not resolve the conflict.

See the [Workbench documentation index](../README.md) for deployment and developer references.

The code view remains editable while the enhanced editor downloads. If you begin editing in the plain text editor, it stays active even after the enhanced editor is ready. Switch explicitly to preserve the current text and selection; the editor-local undo history starts over. If the enhanced editor cannot load, you can continue editing and applying the draft in plain text.
