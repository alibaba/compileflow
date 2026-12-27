# BPMN Designer Developer Guide

The BPMN designer is built into CompileFlow Workbench and is not published as a standalone React component library.
This guide covers its implementation and extension points.

## Scope

The BPMN designer provides:

- X6-based visual editing.
- Node, edge, action, loop, and invocation-policy properties.
- XML import, synchronized XML editing, and export.
- Local workspace persistence and snapshots.
- Undo, redo, clipboard, search, validation, and canvas controls.

The designer supports editing only the CompileFlow-supported BPMN subset.

## Code Entry Points

| Area                       | Path                                                                |
| -------------------------- | ------------------------------------------------------------------- |
| Designer composition       | `web/src/authoring/designer/components/BpmnDesigner.tsx`            |
| Canvas adapter             | `web/src/authoring/designer/components/BpmnCanvas.tsx`              |
| Palette                    | `web/src/authoring/designer/components/BpmnNodePalette.tsx`         |
| Property panel             | `web/src/authoring/designer/components/BpmnPropertiesPanel.tsx`     |
| Node type union            | `web/src/shared/processes/types/bpmnNodeTypes.ts`                   |
| XML codec                  | `web/src/shared/processes/serialization/bpmnXmlCodec.ts`            |
| Validation entry           | `web/src/authoring/designer/validation/BpmnValidator.ts`            |
| Shared topology validation | `web/src/authoring/designer/validation/ProcessTopologyValidator.ts` |
| Editor state               | `web/src/authoring/designer/store/`                                 |

## Supported Elements

The palette and `BpmnNodeType` define ten node types:

| Category    | Types                                   |
| ----------- | --------------------------------------- |
| Events      | Start event, end event                  |
| Tasks       | Service task, script task, receive task |
| Gateways    | Exclusive, parallel, inclusive          |
| Composition | Call activity, embedded subprocess      |

Sequence flows support conditions and default-flow semantics. Activity loop settings are limited to the
CompileFlow-supported standard-loop and sequential or parallel multi-instance behavior, including optional ordered output.
Parallel multi-instance requires Durable execution; Workbench's ProcessEngine preview cannot execute parallel multi-instance activities.

Only the elements listed above are editable. `userTask` is outside CompileFlow's supported BPMN subset.
An embedded `subProcess` contains a nested graph. Editor nodes record their container in `parentId`, and the XML codec reads and writes each nested container recursively. Validation checks that each container has its own start, end, and connected paths. It rejects event subprocesses and sequence flows that cross containers.

Receive tasks inside a subprocess require Durable. `ProcessEngine` cannot suspend execution inside a subprocess, loop, or concurrent region.

The in-browser simulator stops when it reaches an embedded subprocess. Use preview on the appropriate Server target to
verify execution; simulation does not flatten or approximate nested control flow.

Service tasks serialize one `cf:action` with `type="class"` or `type="bean"`. Set each input's **Method parameter name** to the corresponding parameter on the declared Java class or interface. The up and down controls change the evaluation order of the inputs. Server preflight checks the names and declared types against the application classpath.

Script tasks use the native `scriptFormat` attribute and `script` element, including `scriptFormat="java"` for Java source. New script-task nodes start with `scriptFormat="qlexpress"`.
Imported script-language values are preserved; a missing or empty language remains an incomplete draft reported by validation.
Workbench Server includes the QLExpress and MVEL executors through the optional
`compileflow-script-qlexpress` and `compileflow-script-mvel` modules. Applications embedding the engine can add the appropriate
module; executors are discovered through JDK service declarations. MVEL compilation occurs at evaluation time, not during preflight. The XML codec also round-trips process variables, action and call-activity mappings,
message definitions, plain-text documentation, BPMN DI geometry, and sequence-flow waypoints.

See [Supported surfaces](../../../docs/en/architecture/supported-surfaces.md) for what the engine can execute. If imported XML uses unsupported elements, the designer must reject it or show a warning, rather than imply that the flow will run.

## State And XML

Redux stores the editor model and undo history. X6 draws that model and reports user interactions; it does not keep a separate process model. The parser converts XML to editor state, and the writer converts the state back to XML. The XML editing buffer is separate from the canvas until applied. If the canvas changes while the buffer is dirty, applying or saving the stale buffer is rejected until the author explicitly keeps the canvas or replaces it with the XML.

Keep these rules:

- Update structured state from property panels and graph interactions.
- Generate XML through the format writer.
- Preserve parser warnings and surface them to the user.
- Never patch XML with regular-expression or substring replacement.
- Expose a graph instance only through the development-only debug handle when
  `VITE_COMPILEFLOW_DEBUG=true`; never create format-specific global handles.

## Action And Expression Safety

Service-task and script-task configuration must map to the executable subset accepted by the Java engine. Client-side
simulation uses the allowlisted interpreter in
[`safeExpressionEvaluator.ts`](../../web/src/authoring/designer/simulation/safeExpressionEvaluator.ts); it must not use
`eval`, `new Function`, DOM access, or arbitrary JavaScript execution.

The simulator evaluates only a small Java condition subset using declared variable types. It rejects unsupported or ambiguous operations rather than applying JavaScript coercion. Script preview accepts a limited set of Java return expressions and QLExpress scalar expressions. It reads mapped inputs by name and writes only through a declared output mapping. Assignments and unsupported script features stop the simulation. Initial values are restricted to declared `param` variables. An unmapped service visit can finish with `traced`, which lists skipped calls and assumes success for path selection. An input or output mapping stops simulation at the service. Simulation cannot establish that a definition is executable. Use strict preflight and, for trusted definitions, preview on a Server configured for the intended engine.

## Validation

Validation covers:

- Required start/end structure.
- Supported node and connection types.
- Reachability and topology.
- Gateway conditions and defaults.
- Required action/script fields.
- Supported loop configuration.

User-visible messages use i18n keys. Tests should assert stable finding codes and severity rather than translated prose.

## Adding Or Changing A Node Type

Keep these parts synchronized when adding or changing a node type:

1. Type union and property types.
2. Palette and X6 registration.
3. Property configuration and editor.
4. XML parser and writer.
5. Validation rules.
6. i18n labels.
7. Unit tests and relevant E2E coverage.
8. Supported-surface documentation when engine behavior changes.

Expose a node in the palette only after the Java parser, validator, generator, and runtime support it.

## Verification

Run from `compileflow-workbench/`:

```bash
pnpm install --frozen-lockfile
pnpm --filter @compileflow/workbench-web type-check
pnpm --filter @compileflow/workbench-web lint
pnpm --filter @compileflow/workbench-web test
pnpm --filter @compileflow/workbench-web test:e2e:smoke
```

Use `pnpm verify:delivery` for the Workbench delivery gate.
