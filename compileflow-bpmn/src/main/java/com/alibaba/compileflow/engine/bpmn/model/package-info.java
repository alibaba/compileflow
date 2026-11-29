/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
/**
 * BPMN 2.0 process definition model.
 *
 * <p>This package contains the executable subset of BPMN 2.0 elements that
 * CompileFlow supports. Executable elements are parsed through
 * {@code BpmnElementParserRegistry}, normalized by
 * {@code BpmnSemanticFrontend}, and realized by the shared runtime backends.
 * Definitions that use unsupported node types fail {@code preflight} with a
 * clear error.
 *
 * <h2>Executable subset</h2>
 *
 * <ul>
 *   <li>{@link StartEvent}, {@link EndEvent}</li>
 *   <li>{@link ServiceTask}, {@link ScriptTask}, {@link ReceiveTask}</li>
 *   <li>{@link IntermediateCatchEvent} with message or timer definitions</li>
 *   <li>{@link ExclusiveGateway}, {@link ParallelGateway}, {@link InclusiveGateway}</li>
 *   <li>{@link SubProcess}, {@link CallActivity}</li>
 *   <li>{@link MultiInstanceLoopCharacteristics}, {@link StandardLoopCharacteristics}</li>
 *   <li>{@link Message}, {@link SequenceFlow}</li>
 * </ul>
 *
 * <p>See {@code docs/en/node-support.md} for the user-facing supported subset
 * and {@code docs/en/specifications/bpmn-extensions.md} for the CompileFlow BPMN
 * extension contract.
 *
 * <h2>Unsupported elements</h2>
 *
 * <p>Elements that CompileFlow cannot execute (userTask, manualTask,
 * businessRuleTask, sendTask, boundaryEvent, unsupported intermediate events, signal,
 * choreography, collaboration, conversation, global task family, data
 * stores, and resource roles) are outside the supported process model. Durable
 * executes the same supported subset with persisted execution state; it does not
 * add support for these BPMN elements.
 *
 * <p>Unknown or unsupported elements fail parsing because the parser registry has
 * no implementation for them. Standard {@code documentation} and {@code BPMNDiagram}
 * metadata subtrees are skipped. The {@code incoming} and {@code outgoing} reference
 * lists may be omitted. When supplied, each list must match the node's corresponding
 * {@link SequenceFlow} endpoints exactly, without duplicates. Executable transitions
 * are built from {@code SequenceFlow} definitions.
 *
 * <h2>Stability</h2>
 * <p>
 * Classes in this package are an internal implementation detail of the
 * {@code compileflow-bpmn} module. They are not part of the public
 * CompileFlow API surface (see {@code docs/en/architecture/supported-surfaces.md}).
 *
 * @author yusu
 */
package com.alibaba.compileflow.engine.bpmn.model;
