# Flow diagram examples

The Mermaid files in [`docs/examples/flow-diagrams`](../../examples/flow-diagrams/) illustrate branches, merges, and
nested gateways. They are diagrams for reading and discussion, not executable TBBPM or BPMN definitions.

| File                                                                                                  | Shows                          |
| ----------------------------------------------------------------------------------------------------- | ------------------------------ |
| [`sampleBranchMerge.mermaid`](../../examples/flow-diagrams/sampleBranchMerge.mermaid)                 | Simple branch and merge        |
| [`complexBranchMerge.mermaid`](../../examples/flow-diagrams/complexBranchMerge.mermaid)               | Multiple branches and merges   |
| [`simple4LevelGateway.mermaid`](../../examples/flow-diagrams/simple4LevelGateway.mermaid)             | Four decision levels (structure) |
| [`nested4LevelGateway.mermaid`](../../examples/flow-diagrams/nested4LevelGateway.mermaid)             | Four nested gateway levels     |
| [`ultraComplexStructureFlow.mermaid`](../../examples/flow-diagrams/ultraComplexStructureFlow.mermaid) | Combined control-flow shapes   |

Open a file in a Mermaid editor, or copy its contents into a Mermaid code block in a Markdown viewer. To render an SVG from the repository root:

```bash
pnpm dlx @mermaid-js/mermaid-cli@11.17.0 \
  -i docs/examples/flow-diagrams/sampleBranchMerge.mermaid \
  -o sampleBranchMerge.svg
```

When implementing a diagram, check the [node support list](../node-support.md) and
[process format reference](../specifications/process-formats.md) for supported nodes and transition rules.
