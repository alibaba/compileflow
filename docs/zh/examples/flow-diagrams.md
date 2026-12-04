# 流程图示例

[`docs/examples/flow-diagrams`](../../examples/flow-diagrams/) 中的 Mermaid 文件用于展示分支、汇合与嵌套网关，
供阅读和讨论；它们不能作为 TBBPM 或 BPMN 流程定义执行。

| 文件                                                                                                  | 内容           |
| ----------------------------------------------------------------------------------------------------- | -------------- |
| [`sampleBranchMerge.mermaid`](../../examples/flow-diagrams/sampleBranchMerge.mermaid)                 | 简单分支与汇合 |
| [`complexBranchMerge.mermaid`](../../examples/flow-diagrams/complexBranchMerge.mermaid)               | 多分支与汇合   |
| [`simple4LevelGateway.mermaid`](../../examples/flow-diagrams/simple4LevelGateway.mermaid)             | 四级决策结构   |
| [`nested4LevelGateway.mermaid`](../../examples/flow-diagrams/nested4LevelGateway.mermaid)             | 四层嵌套网关   |
| [`ultraComplexStructureFlow.mermaid`](../../examples/flow-diagrams/ultraComplexStructureFlow.mermaid) | 分支、汇合与嵌套的组合 |

可用 Mermaid 编辑器打开这些文件，也可将内容复制到 Markdown 的 Mermaid 代码块中查看。也可以从仓库根目录生成 SVG：

```bash
pnpm dlx @mermaid-js/mermaid-cli@11.17.0 \
  -i docs/examples/flow-diagrams/sampleBranchMerge.mermaid \
  -o sampleBranchMerge.svg
```

将图示实现为流程定义时，请先查阅[节点支持列表](../node-support.md)与[流程格式参考](../specifications/process-formats.md)，
确认所用节点和转移规则受支持。
