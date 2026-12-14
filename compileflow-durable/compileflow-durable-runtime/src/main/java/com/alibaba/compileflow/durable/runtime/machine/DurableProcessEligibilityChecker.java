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
package com.alibaba.compileflow.durable.runtime.machine;

import com.alibaba.compileflow.durable.runtime.state.DurableJsonFields;
import com.alibaba.compileflow.common.text.UnicodeText;
import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierSnapshot;
import com.alibaba.compileflow.durable.runtime.state.ProcessStateField;
import com.alibaba.compileflow.durable.api.wait.WaitOutcome;
import com.alibaba.compileflow.durable.api.effect.EffectRecoveryPlan;
import com.alibaba.compileflow.durable.api.effect.EffectReconcileOutcome;
import com.alibaba.compileflow.durable.api.validation.DurablePayload;
import com.alibaba.compileflow.durable.api.validation.DurableScheduleTime;
import com.alibaba.compileflow.engine.core.controlflow.GatewayBranchKey;
import com.alibaba.compileflow.engine.core.controlflow.GatewayBranchPlan;
import com.alibaba.compileflow.engine.core.controlflow.GatewayPlan;
import com.alibaba.compileflow.engine.core.controlflow.StructuredControlFlowPlan;
import com.alibaba.compileflow.engine.core.classloader.ProcessClassLoaderResolver;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import com.alibaba.compileflow.engine.core.java.compiler.JdkJavaCompiler;
import com.alibaba.compileflow.engine.core.runtime.action.ProcessActionInvoker;
import com.alibaba.compileflow.engine.core.runtime.expression.RuntimeExpression;
import com.alibaba.compileflow.engine.core.runtime.expression.RuntimeExpressionCompiler;
import com.alibaba.compileflow.engine.core.runtime.script.JavaSourceScriptExecutor;
import com.alibaba.compileflow.engine.core.model.action.ActionExecution;
import com.alibaba.compileflow.engine.core.model.action.EffectiveInvocationPolicy;
import com.alibaba.compileflow.engine.core.semantic.plan.ActionInvocation;
import com.alibaba.compileflow.engine.core.semantic.plan.ActionPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.AwaitPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.WaitDeadline;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessCallPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.IterationPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.OperationPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.EffectPolicyPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.TimerPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ReconcilePlan;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.core.type.DataTypes;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.spi.script.ScriptException;
import com.alibaba.compileflow.engine.spi.script.ScriptExecutor;
import com.alibaba.compileflow.engine.spi.script.ScriptProgramSpec;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Fail-closed capability check for lowering source-neutral Process semantics to Durable execution.
 *
 * @author yusu
 */
final class DurableProcessEligibilityChecker {
    private static final int MAX_PERSISTED_ELEMENT_ID_CHARACTERS = 128;
    private final ScriptExecutorRegistry scriptExecutors;
    private final DurableExpressionValidator expressionValidator;
    private final boolean admission;

    DurableProcessEligibilityChecker(ScriptExecutorRegistry scriptExecutors,
            DurableExpressionValidator expressionValidator, boolean admission) {
        this.admission = admission;
        this.scriptExecutors = Objects.requireNonNull(scriptExecutors, "scriptExecutors");
        this.expressionValidator = Objects.requireNonNull(expressionValidator, "expressionValidator");
    }

    /**
     * Checks Process-owned Durable structure without requiring deployment capabilities.
     */
    DurableProcessEligibility checkStructure(ProcessSemanticPlan semanticPlan, StructuredControlFlowPlan structuredPlan) {
        return check(semanticPlan, structuredPlan, false, false);
    }

    /**
     * Checks both Durable structure and current deployment capabilities.
     */
    DurableProcessEligibility check(ProcessSemanticPlan semanticPlan, StructuredControlFlowPlan structuredPlan) {
        List<DurableProcessEligibility.Problem> problems =
                new ArrayList<>(check(semanticPlan, structuredPlan, true, true).problems());
        problems.addAll(checkJavaActions(semanticPlan).problems());
        return new DurableProcessEligibility(problems);
    }

    /**
     * Prepares Java signatures available on the deployment host without resolving Beans or running user code.
     * A worker restoring a stored definition checks the adapter for its particular claim at dispatch time.
     */
    DurableProcessEligibility checkJavaActions(ProcessSemanticPlan semantics) {
        ClassLoader loader = ProcessClassLoaderResolver.resolveEffectiveClassLoader(null, getClass());
        ProcessActionInvoker actions =
                new ProcessActionInvoker(ProcessComponentResolver.disabled(), scriptExecutors, loader);
        List<DurableProcessEligibility.Problem> problems = new ArrayList<>();
        for (ProcessSemanticPlan.NodePlan node : semantics.getNodes().values()) {
            if (node.operation() instanceof ActionPlan action && !(action.invocation() instanceof ActionInvocation.Script)) {
                try {
                    actions.validate(action);
                } catch (RuntimeException | LinkageError failure) {
                    problems.add(problem("DURABLE_ACTION_SIGNATURE_INVALID", node.id(), signatureFailure(failure)));
                }
            }
        }
        return new DurableProcessEligibility(problems);
    }

    /**
     * Checks deployment capability prerequisites, leaving expression validation and binding to lowering.
     */
    DurableProcessEligibility checkForLowering(ProcessSemanticPlan semanticPlan,
            StructuredControlFlowPlan structuredPlan) {
        return check(semanticPlan, structuredPlan, true, false);
    }

    private DurableProcessEligibility check(ProcessSemanticPlan semantics, StructuredControlFlowPlan structure,
            boolean deploymentCapabilities, boolean validateExpressions) {
        ProcessSemanticPlan semanticPlan = Objects.requireNonNull(semantics, "semanticPlan");
        StructuredControlFlowPlan structuredPlan = Objects.requireNonNull(structure, "structuredPlan");
        List<DurableProcessEligibility.Problem> problems = new ArrayList<>();
        validateVariables(semanticPlan, problems);
        validateNodes(semanticPlan, deploymentCapabilities, validateExpressions, problems);
        validateConcurrency(semanticPlan, structuredPlan, problems);
        validateStaticFrontierCapacity(semanticPlan, structuredPlan, problems);
        validateStaticBranchDepth(semanticPlan, structuredPlan, problems);
        return new DurableProcessEligibility(problems);
    }

    private void validateVariables(ProcessSemanticPlan semantics, List<DurableProcessEligibility.Problem> problems) {
        for (ProcessSemanticPlan.VariablePlan variable : semantics.getVariables().values()) {
            if (variable.name().codePointCount(0, variable.name().length()) > ProcessStateField.MAX_NAME_CHARACTERS) {
                problems.add(
                        problem("DURABLE_VARIABLE_NAME_TOO_LONG", null,
                                "Durable Process variable names must not exceed "
                                + ProcessStateField.MAX_NAME_CHARACTERS + " characters: " + variable.name()));
            }
            validateJsonField(null, "Process variable", variable.name(), problems);
            validateValueType(null, "Process variable", variable.name(), variable.dataType(), problems);
            if (variable.name().startsWith("__cf_")) {
                problems.add(
                        problem("DURABLE_RESERVED_VARIABLE_PREFIX", null,
                                "Process variables must not use the Kernel-reserved __cf_ prefix: " + variable.name()));
            }
        }
    }

    private void validateNodes(ProcessSemanticPlan semantics, boolean deploymentCapabilities,
            boolean validateExpressions, List<DurableProcessEligibility.Problem> problems) {
        for (ProcessSemanticPlan.NodePlan node : semantics.getNodes().values()) {
            if (node.id().codePointCount(0, node.id().length()) > MAX_PERSISTED_ELEMENT_ID_CHARACTERS) {
                problems.add(
                        problem("DURABLE_ELEMENT_ID_TOO_LONG", node.id(),
                                "Durable element identifiers must not exceed " + MAX_PERSISTED_ELEMENT_ID_CHARACTERS + " characters"));
            }
            if (node.scopeBoundary() != null && node.operation() != null) {
                problems.add(
                        problem("DURABLE_SCOPED_OPERATION_UNSUPPORTED", node.id(),
                                "A scoped activity cannot also declare an operation in the Durable target"));
            }
            if (node.iteration() != null && node.scopeBoundary() == null && node.operation() == null) {
                problems.add(
                        problem("DURABLE_ITERATION_BODY_REQUIRED", node.id(),
                                "An iteration must own a scope or operation body"));
            }
            validateOperation(semantics, node, deploymentCapabilities, problems);
            validateLiteralSchedule(node, problems);
            validateIteration(semantics, node, problems);
            if (validateExpressions) {
                validateExpressions(semantics, node, problems);
            }
        }
    }

    private void validateOperation(ProcessSemanticPlan semantics, ProcessSemanticPlan.NodePlan node,
            boolean deploymentCapabilities, List<DurableProcessEligibility.Problem> problems) {
        OperationPlan operation = node.operation();
        if (operation instanceof AwaitPlan await) {
            validateWaitOutputs(semantics, node.id(), await, problems);
            return;
        }
        if (operation == null || operation instanceof TimerPlan) {
            return;
        }
        if (operation instanceof ActionPlan action) {
            validateAction(semantics, node.id(), action, deploymentCapabilities, problems);
            return;
        }
        if (operation instanceof ProcessCallPlan) {
            return;
        }
        throw new IllegalStateException("Unclassified OperationPlan variant " + operation.getClass().getName());
    }

    // DurableValueSerializer needs a concrete schema to copy and restore each declared value.
    // A wildcard inside a Java expression is not itself a value declaration.
    private static void validateValueType(String nodeId, String role, String name, String type,
            List<DurableProcessEligibility.Problem> problems) {
        if (type.indexOf('?') >= 0) {
            problems.add(
                    problem("DURABLE_WILDCARD_TYPE_UNSUPPORTED", nodeId,
                            role + " '" + name + "' must use concrete type arguments instead of wildcards"));
        }
    }

    private void validateJsonField(String nodeId, String role, String name,
            List<DurableProcessEligibility.Problem> problems) {
        if (admission && DurableJsonFields.isTypeIdentifier(name)) {
            problems.add(
                    problem("DURABLE_RESERVED_JSON_FIELD", nodeId,
                            role + " cannot use a reserved JSON type identifier: " + name));
        }
    }

    private void validateWaitOutputs(ProcessSemanticPlan semantics, String nodeId, AwaitPlan await,
            List<DurableProcessEligibility.Problem> problems) {
        validateWaitTarget(semantics, nodeId, await.outcomeVariable(), WaitOutcome.class.getName(), "outcomeVariable",
                "DURABLE_WAIT_OUTCOME_TARGET_INVALID", problems);
        validateWaitTarget(semantics, nodeId, await.resolvedAtVariable(), java.time.Instant.class.getName(),
                "resolvedAtVariable", "DURABLE_WAIT_RESOLVED_AT_TARGET_INVALID", problems);
        if (await.outputs().size() > DurablePayload.MAX_INPUT_ENTRIES) {
            problems.add(
                    problem("DURABLE_WAIT_OUTPUT_LIMIT_EXCEEDED", nodeId,
                            "Durable Wait outputs must not exceed " + DurablePayload.MAX_INPUT_ENTRIES + " fields"));
        }
        // Count name quotes, colon, separator and the smallest provable JSON value.
        // Recovery retains the original one-byte bound so a pinned Run can still take its timeout.
        // Two object braces replace the omitted final separator for a nonempty contract.
        long minimumPayloadBytes = await.outputs().isEmpty() ? 2L : 1L;
        for (var output : await.outputs()) {
            validateJsonField(nodeId, "Wait output source", output.source(), problems);
            int valueBytes = admission ? minimumValueBytes(output.targetType()) : 1;
            minimumPayloadBytes += output.source().getBytes(StandardCharsets.UTF_8).length + 4L + valueBytes;
            if (output.source().codePointCount(0, output.source().length()) > DurablePayload.MAX_KEY_CHARACTERS) {
                problems.add(
                        problem("DURABLE_WAIT_OUTPUT_SOURCE_TOO_LONG", nodeId,
                                "Durable Wait output source names must not exceed " + DurablePayload.MAX_KEY_CHARACTERS
                                + " characters: " + output.source()));
            }
            validateWaitTarget(semantics, nodeId, output.target(), output.targetType(), "output target",
                    "DURABLE_WAIT_OUTPUT_TARGET_INVALID", problems);
        }
        if (minimumPayloadBytes > DurablePayload.defaultMaxEncodedBytes()) {
            problems.add(
                    problem("DURABLE_WAIT_OUTPUT_LIMIT_EXCEEDED", nodeId,
                            "Durable Wait output contract requires at least " + minimumPayloadBytes
                            + " JSON bytes, exceeding the completion payload limit of "
                            + DurablePayload.defaultMaxEncodedBytes()));
        }
    }

    private static int minimumValueBytes(String type) {
        // Never resolve application classes or assume their JSON shape during structural validation.
        // null needs four bytes, even for nullable types. Unknown types retain the one-byte floor.
        if (type.endsWith("[]") || type.startsWith("java.util.List<") || type.startsWith("java.util.Collection<")
                || type.startsWith("java.util.Map<")) {
            return 2;
        }
        return switch (DataTypes.normalizeToObjectTypeName(type)) {
            // true
            case "java.lang.Boolean" -> 4;
            // "a" or 0.0
            case "java.lang.Character", "java.lang.Float", "java.lang.Double" -> 3;
            // ""
            case "String", "java.lang.String" -> 2;
            default -> 1;
        };
    }

    private static void validateWaitTarget(ProcessSemanticPlan semantics, String nodeId, String name, String type,
            String role, String code, List<DurableProcessEligibility.Problem> problems) {
        if (name == null) {
            return;
        }
        ProcessSemanticPlan.VariablePlan target = semantics.getVariables().get(name);
        ProcessSemanticPlan.VisibleVariable visible = semantics.visibleVariables(nodeId).get(name);
        if (target == null || visible == null || visible.origin() != ProcessSemanticPlan.VisibleVariable.Origin.PROCESS
                || !type.equals(target.dataType())) {
            problems.add(problem(code, nodeId, "Wait " + role + " must name a visible " + type + " Process variable"));
        }
    }

    private void validateAction(ProcessSemanticPlan semantics, String nodeId, ActionPlan action,
            boolean deploymentCapabilities, List<DurableProcessEligibility.Problem> problems) {
        if (action.execution() == null) {
            problems.add(
                    problem("DURABLE_ACTION_EXECUTION_REQUIRED", nodeId,
                            "Action must explicitly declare execution=\"replayable|effect\""));
        }
        if (!defaultPolicy(action.invocationPolicy())) {
            problems.add(
                    problem("DURABLE_INVOCATION_POLICY_UNSUPPORTED", nodeId,
                            "Durable actions cannot use ProcessRuntime invocationPolicy"));
        }
        validateInvocation(nodeId, action.invocation(),
                action.invocation() instanceof ActionInvocation.Script ? action.scriptProgramSpec() : null,
                deploymentCapabilities, problems);
        for (ActionPlan.Input input : action.inputs()) {
            if (input.source() instanceof ActionPlan.InputSource.EffectId) {
                if (deploymentCapabilities) {
                    validateEffectIdType(nodeId, input.target(), input.declaredType(), problems);
                }
            } else {
                validateValueType(nodeId, "Action input", input.target(), input.declaredType(), problems);
                if (action.execution() == ActionExecution.EFFECT) {
                    validateJsonField(nodeId, "Effect input", input.target(), problems);
                }
            }
        }
        if (action.execution() == ActionExecution.EFFECT) {
            if (action.effectPolicy().reconcileAction() != null) {
                validateReconcile(nodeId, action.inputs(), action.effectPolicy().reconcileAction(),
                        deploymentCapabilities, problems);
            }
            validateRecoveryPlanVariable(semantics, nodeId, action.effectPolicy(), problems);
        }
    }

    private void validateReconcile(String nodeId, List<ActionPlan.Input> originalInputs, ReconcilePlan reconcile,
            boolean deploymentCapabilities, List<DurableProcessEligibility.Problem> problems) {
        if (!deploymentCapabilities) {
            return;
        }
        ClassLoader loader = ProcessClassLoaderResolver.resolveEffectiveClassLoader(null, getClass());
        validateRequestMappings(nodeId, originalInputs, reconcile, loader, problems);
        for (ReconcilePlan.Input input : reconcile.inputs()) {
            if (input.source() instanceof ReconcilePlan.InputSource.EffectId) {
                validateEffectIdType(nodeId, input.target(), input.declaredType(), problems);
            }
        }
        if (reconcile.invocation() instanceof ActionInvocation.Script script) {
            if (scriptExecutors.getLanguageNames().contains(script.language())
                    && scriptExecutors.getScriptExecutor(script.language()) instanceof JavaSourceScriptExecutor) {
                problems.add(
                        problem("DURABLE_RECONCILE_SCRIPT_UNSUPPORTED", nodeId,
                                "The built-in Java script executor cannot return EffectReconcileOutcome. "
                                + "Use a Java class, a bean, or a script executor supporting the reconcile result type."));
                return;
            }
            validateInvocation(nodeId, script, reconcile.scriptProgramSpec(), true, problems);
            return;
        }
        try {
            ProcessActionInvoker.validateReconcileResult(reconcile, EffectReconcileOutcome.class, loader);
        } catch (RuntimeException | LinkageError failure) {
            problems.add(
                    problem("DURABLE_RECONCILE_SIGNATURE_INVALID", nodeId,
                            "The declared reconcile method must accept its input signature and be able to return "
                            + EffectReconcileOutcome.class.getSimpleName() + ": " + signatureFailure(failure)));
        }
    }

    DurableProcessEligibility checkRequestMappings(ProcessSemanticPlan semantics) {
        var problems = new ArrayList<DurableProcessEligibility.Problem>();
        ClassLoader loader = ProcessClassLoaderResolver.resolveEffectiveClassLoader(null, getClass());
        for (ProcessSemanticPlan.NodePlan node : semantics.getNodes().values()) {
            if (node.operation() instanceof ActionPlan action && action.effectPolicy() != null
                    && action.effectPolicy().reconcileAction() != null) {
                validateRequestMappings(node.id(), action.inputs(), action.effectPolicy().reconcileAction(), loader,
                        problems);
            }
        }
        return new DurableProcessEligibility(problems);
    }

    private static void validateRequestMappings(String nodeId, List<ActionPlan.Input> originalInputs,
            ReconcilePlan reconcile, ClassLoader loader, List<DurableProcessEligibility.Problem> problems) {
        Map<String, String> requestTypes = new LinkedHashMap<>();
        for (ActionPlan.Input input : originalInputs) {
            if (!(input.source() instanceof ActionPlan.InputSource.EffectId)) {
                requestTypes.put(input.target(), input.declaredType());
            }
        }
        for (ReconcilePlan.Input input : reconcile.inputs()) {
            if (input.source() instanceof ReconcilePlan.InputSource.RequestField field) {
                String source = requestTypes.get(field.name());
                try {
                    if (source == null || !canMapRequest(source, input.declaredType(), loader)) {
                        problems.add(
                                problem("DURABLE_RECONCILE_INPUT_TYPE_INVALID", nodeId,
                                        "Effect request field '" + field.name() + "' of type " + source
                                        + " cannot map to reconcile input '" + input.target() + "' of type "
                                        + input.declaredType()));
                    }
                } catch (RuntimeException | LinkageError unavailable) {
                    problems.add(
                            problem("DURABLE_RECONCILE_INPUT_TYPE_UNAVAILABLE", nodeId, signatureFailure(unavailable)));
                }
            }
        }
    }

    private static boolean canMapRequest(String source, String target, ClassLoader loader) {
        if (!DataTypes.canTransfer(DataTypes.getJavaClass(source, loader), DataTypes.getJavaClass(target, loader))) {
            return false;
        }
        if (target.indexOf('<') >= 0 && !source.equals(target)) {
            RuntimeExpression assignment = new RuntimeExpression("request", RuntimeExpression.Kind.VALUE,
                    List.of(new RuntimeExpression.Binding("request", source)), target);
            try {
                new RuntimeExpressionCompiler(new JdkJavaCompiler(), JavaDiagnosticsConfig.defaults())
                    .compile("effect.request", List.of(assignment), loader);
            } catch (CompileFlowException failure) {
                if (failure.getErrorCode() == ErrorCode.CF_COMPILE_002 && failure.getCause() == null) {
                    return false;
                }
                throw failure;
            }
        }
        return true;
    }

    private static String signatureFailure(Throwable failure) {
        String message = Objects.toString(failure.getMessage(), failure.getClass().getSimpleName());
        // javac returns multi-line diagnostics; eligibility problems carry single-line text.
        String detail = UnicodeText.strip(message.replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]+", " "));
        return detail.isEmpty() ? "Invalid Java Action signature" : detail;
    }

    private static void validateEffectIdType(String nodeId, String target, String type,
            List<DurableProcessEligibility.Problem> problems) {
        try {
            ClassLoader loader =
                    ProcessClassLoaderResolver.resolveEffectiveClassLoader(null, DurableProcessEligibilityChecker.class);
            if (DataTypes.getJavaClass(type, loader).isAssignableFrom(String.class)) {
                if (type.indexOf('<') >= 0) {
                    // For example, Comparable<String> accepts a String, while Comparable<Integer> does not.
                    RuntimeExpression assignment =
                            new RuntimeExpression("(java.lang.String) null", RuntimeExpression.Kind.VALUE, List.of(),
                                    type);
                    new RuntimeExpressionCompiler(new JdkJavaCompiler(), JavaDiagnosticsConfig.defaults())
                        .compile("effect.id", List.of(assignment), loader);
                }
                return;
            }
        } catch (RuntimeException | LinkageError invalidType) {
            // Report the invalid declaration at the mapping and its owning node.
        }
        problems.add(
                problem("DURABLE_EFFECT_ID_TYPE_INVALID", nodeId,
                        "Effect ID input '" + target + "' must accept a java.lang.String, declared type: " + type));
    }

    private static void validateRecoveryPlanVariable(ProcessSemanticPlan semantics, String nodeId,
            EffectPolicyPlan policy, List<DurableProcessEligibility.Problem> problems) {
        if (!policy.dynamic()) {
            return;
        }
        ProcessSemanticPlan.VisibleVariable source =
                semantics.visibleVariables(nodeId).get(policy.recoveryPlanVariable());
        if (source == null) {
            problems.add(
                    problem("DURABLE_EFFECT_RECOVERY_PLAN_VARIABLE_UNKNOWN", nodeId,
                            "Effect recoveryPlanVariable references an unknown variable '" + policy.recoveryPlanVariable() + "'"));
        } else if (!EffectRecoveryPlan.class.getName().equals(source.typeName())) {
            problems.add(
                    problem("DURABLE_EFFECT_RECOVERY_PLAN_VARIABLE_TYPE", nodeId,
                            "Effect recoveryPlanVariable must declare " + EffectRecoveryPlan.class.getName()));
        }
    }

    private void validateInvocation(String nodeId, ActionInvocation invocation, ScriptProgramSpec scriptProgram,
            boolean deploymentCapabilities, List<DurableProcessEligibility.Problem> problems) {
        if (invocation instanceof ActionInvocation.ClassMethod || invocation instanceof ActionInvocation.Bean) {
            return;
        }
        if (invocation instanceof ActionInvocation.Script script) {
            String language;
            try {
                language = ScriptExecutor.requireCanonicalLanguage(script.language());
            } catch (RuntimeException failure) {
                problems.add(problem("DURABLE_SCRIPT_LANGUAGE_INVALID", nodeId, failure.getMessage()));
                return;
            }
            if (!deploymentCapabilities) {
                return;
            }
            if (!scriptExecutors.getLanguageNames().contains(language)) {
                problems.add(
                        problem("DURABLE_SCRIPT_EXECUTOR_NOT_REGISTERED", nodeId,
                                "No ScriptExecutor is registered for language '" + language + "'"));
                return;
            }
            try {
                scriptExecutors.validate(scriptProgram);
            } catch (RuntimeException failure) {
                String classification =
                        failure instanceof ScriptException scriptFailure ? scriptFailure.kind().name() : "PROVIDER_"
                        + "REJECTED";
                problems.add(
                        problem("DURABLE_SCRIPT_INVALID", nodeId,
                                "Script source is invalid for language '" + language + "' (" + classification + ")"));
            }
            return;
        }
        throw new IllegalStateException("Unclassified ActionInvocation variant " + invocation.getClass().getName());
    }

    private static void validateLiteralSchedule(ProcessSemanticPlan.NodePlan node,
            List<DurableProcessEligibility.Problem> problems) {
        try {
            if (node.operation() instanceof AwaitPlan await) {
                if (await.deadline() instanceof WaitDeadline.After after) {
                    DurableScheduleTime.requireDelay(after.value(), "Wait timeout");
                } else if (await.deadline() instanceof WaitDeadline.At at) {
                    DurableScheduleTime.requireWaitDeadlineAt(at.value(), "Wait deadlineAt");
                }
            } else if (node.operation() instanceof TimerPlan timer) {
                if (timer.kind() == TimerPlan.Kind.DURATION_LITERAL) {
                    DurableScheduleTime.requireDelay(Duration.parse(timer.value()), "Timer duration");
                } else if (timer.kind() == TimerPlan.Kind.WAKE_AT_LITERAL) {
                    DurableScheduleTime.requireTimerWakeAt(Instant.parse(timer.value()), "Timer wakeAt");
                }
            }
        } catch (DurableScheduleTime.InvalidValueException failure) {
            problems.add(problem("DURABLE_TIME_INVALID", node.id(), failure.getMessage()));
        }
    }

    private void validateIteration(ProcessSemanticPlan semantics, ProcessSemanticPlan.NodePlan node,
            List<DurableProcessEligibility.Problem> problems) {
        IterationPlan iteration = node.iteration();
        if (iteration == null) {
            return;
        }
        if (iteration instanceof IterationPlan.While) {
            return;
        }
        if (!(iteration instanceof IterationPlan.ForEach forEach)) {
            throw new IllegalStateException("Unclassified IterationPlan variant " + iteration.getClass().getName());
        }
        validateValueType(node.id(), "Foreach item", forEach.itemVariable(), forEach.itemType(), problems);
        if (forEach.execution() != IterationPlan.Execution.PARALLEL) {
            return;
        }
        ProcessSemanticPlan.VisibleVariable input =
                semantics.visibleVariables(node.id()).get(forEach.collectionVariable());
        if (input == null || !listCompatible(input.typeName())) {
            problems.add(
                    problem("DURABLE_MULTI_INSTANCE_INPUT_NOT_LIST", node.id(),
                            "Parallel foreach collection must reference a visible java.util.List-compatible variable"));
        }
    }

    private void validateExpressions(ProcessSemanticPlan semantics, ProcessSemanticPlan.NodePlan node,
            List<DurableProcessEligibility.Problem> problems) {
        validateExpression(semantics, node, node.controlCondition(), DurableExpressionValidator.TargetType.BOOLEAN,
                problems);
        node
            .outgoingTransitions()
            .forEach(transition -> validateExpression(semantics, node, transition.condition(),
                    DurableExpressionValidator.TargetType.BOOLEAN, problems));
        if (node.iteration() instanceof IterationPlan.While loop) {
            validateExpression(semantics, node, loop.condition(), DurableExpressionValidator.TargetType.BOOLEAN,
                    problems);
        }
        if (node.operation() instanceof TimerPlan timer) {
            switch (timer.kind()) {
                case DURATION_LITERAL, WAKE_AT_LITERAL -> {
                    // Literal values contain no expression to validate.
                }
                case DURATION_EXPRESSION -> validateExpression(semantics, node, timer.value(),
                        DurableExpressionValidator.TargetType.DURATION, problems);
                case WAKE_AT_EXPRESSION -> validateExpression(semantics, node, timer.value(),
                        DurableExpressionValidator.TargetType.INSTANT, problems);
                default -> throw new IllegalStateException("Unsupported timer kind: " + timer.kind());
            }
        }
        if (node.operation() instanceof AwaitPlan await && await.deadline() instanceof WaitDeadline.Expression expression) {
            DurableExpressionValidator.TargetType type = expression instanceof WaitDeadline.AfterExpression
                    ? DurableExpressionValidator.TargetType.DURATION
                    : DurableExpressionValidator.TargetType.INSTANT;
            validateExpression(semantics, node, expression.expression(), type, problems);
        }
    }

    private void validateExpression(ProcessSemanticPlan semantics, ProcessSemanticPlan.NodePlan node, String expression,
            DurableExpressionValidator.TargetType targetType, List<DurableProcessEligibility.Problem> problems) {
        if (expression == null) {
            return;
        }
        Map<String, String> visibleTypes = new LinkedHashMap<>();
        semantics
            .visibleVariables(node.id())
            .forEach((name, variable) -> visibleTypes.put(name, variable.typeName()));
        expressionValidator
            .validate(expression, visibleTypes, targetType)
            .forEach(message -> problems.add(problem("DURABLE_EXPRESSION_UNSAFE", node.id(), message)));
    }

    private void validateConcurrency(ProcessSemanticPlan semantics, StructuredControlFlowPlan structure,
            List<DurableProcessEligibility.Problem> problems) {
        validateConcurrentWrites(semantics, structure, problems);
        Set<String> concurrentRegion = new LinkedHashSet<>();
        structure
            .getGatewayPlans()
            .values()
            .stream()
            .filter(GatewayPlan::isSplit)
            .filter(GatewayPlan::isConcurrent)
            .forEach(gateway -> concurrentRegion.addAll(concurrentRegion(semantics, gateway)));

        for (ProcessSemanticPlan.NodePlan node : semantics.getNodes().values()) {
            boolean concurrentAncestor = hasConcurrentAncestor(semantics, node, concurrentRegion);
            boolean parallelIteration =
                    node.iteration() instanceof IterationPlan.ForEach forEach
                    && forEach.execution() == IterationPlan.Execution.PARALLEL;
            if (node.operation() instanceof ProcessCallPlan
                    && (hasParallelIterationAncestor(semantics, node) || parallelIteration)) {
                problems.add(
                        problem("DURABLE_CONCURRENT_CHILD_FAILURE_UNSUPPORTED", node.id(),
                                "A parallel foreach scope cannot contain a Process call"));
            }
            if (parallelIteration && concurrentAncestor) {
                problems.add(
                        problem("DURABLE_NESTED_PARALLELISM_UNSUPPORTED", node.id(),
                                "A parallel foreach cannot be nested inside another concurrent execution scope"));
            }
            GatewayPlan gateway = structure.getGatewayPlan(node.id());
            if (gateway != null && gateway.isSplit() && gateway.isConcurrent()
                    && hasParallelIterationAncestor(semantics, node)) {
                problems.add(
                        problem("DURABLE_NESTED_PARALLELISM_UNSUPPORTED", node.id(),
                                "A parallel foreach iteration cannot fork another concurrent execution scope"));
            }
        }
    }

    private static Set<String> concurrentRegion(ProcessSemanticPlan semantics, GatewayPlan gateway) {
        List<String> starts = semantics
            .requireNode(gateway.getGatewayId())
            .outgoingTransitions()
            .stream()
            .map(ProcessSemanticPlan.TransitionPlan::targetId)
            .toList();
        return regionNodes(semantics, starts, gateway.getConvergenceNodeId());
    }

    private static Set<String> branchRegion(ProcessSemanticPlan semantics, GatewayPlan gateway, String start) {
        return regionNodes(semantics, List.of(start), gateway.getConvergenceNodeId());
    }

    private static Set<String> regionNodes(ProcessSemanticPlan semantics, List<String> starts, String boundary) {
        Set<String> members = new LinkedHashSet<>();
        Deque<String> pending = new ArrayDeque<>(starts);
        while (!pending.isEmpty()) {
            String nodeId = pending.removeFirst();
            if (nodeId.equals(boundary) || !members.add(nodeId)) {
                continue;
            }
            semantics
                .requireNode(nodeId)
                .outgoingTransitions()
                .forEach(transition -> pending.addLast(transition.targetId()));
        }
        return members;
    }

    private static void validateConcurrentWrites(ProcessSemanticPlan semantics, StructuredControlFlowPlan structure,
            List<DurableProcessEligibility.Problem> problems) {
        for (GatewayPlan gateway : structure.getGatewayPlans().values()) {
            if (!gateway.isSplit() || !gateway.isConcurrent()) {
                continue;
            }
            ProcessSemanticPlan.NodePlan node = semantics.requireNode(gateway.getGatewayId());
            Set<String> written = new LinkedHashSet<>();
            Set<String> conflicts = new LinkedHashSet<>();
            for (ProcessSemanticPlan.TransitionPlan transition : node.outgoingTransitions()) {
                // An inclusive default is selected only when no conditional branch is selected.
                if (node.kind() == ProcessSemanticPlan.NodeKind.INCLUSIVE_GATEWAY && transition.condition() == null) {
                    continue;
                }
                GatewayBranchPlan branch =
                        gateway.requireBranch(GatewayBranchKey.of(gateway.getGatewayId(), transition.targetId()));
                for (String target : branch.getWrites()) {
                    if (!written.add(target)) {
                        conflicts.add(target);
                    }
                }
            }
            if (!conflicts.isEmpty()) {
                problems.add(
                        problem("DURABLE_CONCURRENT_VARIABLE_WRITE_CONFLICT", gateway.getGatewayId(),
                                "Concurrent branches have conflicting Process-variable writes: " + String.join(",",
                                        conflicts)));
            }
        }
    }

    private boolean hasConcurrentAncestor(ProcessSemanticPlan semantics, ProcessSemanticPlan.NodePlan node,
            Set<String> concurrentRegion) {
        if (concurrentRegion.contains(node.id())) {
            return true;
        }
        for (
                String scope = node.scopeId();
                !ProcessSemanticPlan.ROOT_SCOPE_ID.equals(scope);
                scope = semantics.parentScope(scope)) {
            ProcessSemanticPlan.NodePlan owner = semantics.requireNode(scope);
            if (concurrentRegion.contains(scope)
                    || owner.iteration() instanceof IterationPlan.ForEach forEach
                    && forEach.execution() == IterationPlan.Execution.PARALLEL) {
                return true;
            }
        }
        return false;
    }

    private boolean hasParallelIterationAncestor(ProcessSemanticPlan semantics, ProcessSemanticPlan.NodePlan node) {
        for (
                String scope = node.scopeId();
                !ProcessSemanticPlan.ROOT_SCOPE_ID.equals(scope);
                scope = semantics.parentScope(scope)) {
            if (semantics.requireNode(scope).iteration() instanceof IterationPlan.ForEach forEach
                    && forEach.execution() == IterationPlan.Execution.PARALLEL) {
                return true;
            }
        }
        return false;
    }

    private void validateStaticFrontierCapacity(ProcessSemanticPlan semantics, StructuredControlFlowPlan structure,
            List<DurableProcessEligibility.Problem> problems) {
        Map<String, Integer> capacities = new LinkedHashMap<>();
        structure
            .getGatewayPlans()
            .values()
            .stream()
            .filter(GatewayPlan::isSplit)
            .forEach(gateway -> staticFrontierCapacity(gateway.getGatewayId(), semantics, structure, capacities,
                    new LinkedHashSet<>()));
        capacities
            .entrySet()
            .stream()
            .filter(entry -> entry.getValue() > ContinuationSnapshot.MAX_FRONTIERS)
            .max(Map.Entry.comparingByValue())
            .ifPresent(entry -> problems.add(
                    problem("DURABLE_STATIC_FRONTIER_LIMIT_EXCEEDED", entry.getKey(),
                            "Static concurrent control flow may require " + entry.getValue()
                            + " frontiers, exceeding the Durable limit of " + ContinuationSnapshot.MAX_FRONTIERS)));
    }

    private int staticFrontierCapacity(String gatewayId, ProcessSemanticPlan semantics,
            StructuredControlFlowPlan structure, Map<String, Integer> capacities, Set<String> visiting) {
        Integer known = capacities.get(gatewayId);
        if (known != null) {
            return known;
        }
        if (!visiting.add(gatewayId)) {
            return ContinuationSnapshot.MAX_FRONTIERS + 1;
        }
        GatewayPlan gateway = structure.requireGatewayPlan(gatewayId);
        List<ProcessSemanticPlan.TransitionPlan> transitions = semantics.requireNode(gatewayId).outgoingTransitions();
        int branches = 1;
        if (gateway.isSplit()) {
            if (!gateway.isConcurrent()) {
                branches = transitions
                    .stream()
                    .mapToInt(transition -> regionFrontierCapacity(branchRegion(semantics, gateway,
                                    transition.targetId()), semantics, structure, capacities, visiting))
                    .max()
                    .orElse(1);
            } else if (semantics.requireNode(gatewayId).kind() == ProcessSemanticPlan.NodeKind.INCLUSIVE_GATEWAY) {
                int conditional = 0;
                int fallback = 0;
                for (ProcessSemanticPlan.TransitionPlan transition : transitions) {
                    int capacity = regionFrontierCapacity(branchRegion(semantics, gateway, transition.targetId()),
                            semantics, structure, capacities, visiting);
                    if (transition.condition() != null) {
                        conditional = saturatingAdd(conditional, capacity);
                    } else {
                        fallback = Math.max(fallback, capacity);
                    }
                }
                branches = Math.max(conditional, fallback);
            } else {
                branches = 0;
                for (ProcessSemanticPlan.TransitionPlan transition : transitions) {
                    branches = saturatingAdd(branches,
                            regionFrontierCapacity(branchRegion(semantics, gateway, transition.targetId()), semantics,
                                    structure, capacities, visiting));
                }
            }
        }
        visiting.remove(gatewayId);
        // Only active branches belong to this peak. The enclosing region or top-level scan
        // measures work after the join, when this gateway no longer owns any frontiers.
        capacities.put(gatewayId, branches);
        return branches;
    }

    private int regionFrontierCapacity(Iterable<String> nodeIds, ProcessSemanticPlan semantics,
            StructuredControlFlowPlan structure, Map<String, Integer> capacities, Set<String> visiting) {
        int result = 1;
        for (String nodeId : nodeIds) {
            GatewayPlan nested = structure.getGatewayPlan(nodeId);
            if (nested != null && nested.isSplit()) {
                result = Math.max(result, staticFrontierCapacity(nodeId, semantics, structure, capacities, visiting));
            }
            if (semantics.ownsScope(nodeId)) {
                result = Math.max(result, scopeFrontierCapacity(nodeId, semantics, structure, capacities, visiting));
            }
        }
        return result;
    }

    private int scopeFrontierCapacity(String scopeId, ProcessSemanticPlan semantics, StructuredControlFlowPlan structure,
            Map<String, Integer> capacities, Set<String> visiting) {
        Integer known = capacities.get(scopeId);
        if (known != null) {
            return known;
        }
        if (!visiting.add(scopeId)) {
            return ContinuationSnapshot.MAX_FRONTIERS + 1;
        }
        // A sequential scope replaces its owner's frontier. Its internal peak is not an extra frontier.
        int result = regionFrontierCapacity(semantics
                    .nodesInScope(scopeId)
                    .stream()
                    .map(ProcessSemanticPlan.NodePlan::id)
                    .toList(), semantics, structure, capacities, visiting);
        visiting.remove(scopeId);
        capacities.put(scopeId, result);
        return result;
    }

    private void validateStaticBranchDepth(ProcessSemanticPlan semantics, StructuredControlFlowPlan structure,
            List<DurableProcessEligibility.Problem> problems) {
        Map<String, Integer> depths = new LinkedHashMap<>();
        structure
            .getGatewayPlans()
            .values()
            .stream()
            .filter(GatewayPlan::isSplit)
            .forEach(gateway -> staticBranchDepth(gateway.getGatewayId(), semantics, structure, depths,
                    new LinkedHashSet<>()));
        depths
            .entrySet()
            .stream()
            .filter(entry -> entry.getValue() > FrontierSnapshot.MAX_BRANCH_FRAMES)
            .max(Map.Entry.comparingByValue())
            .ifPresent(entry -> problems.add(
                    problem("DURABLE_STATIC_BRANCH_DEPTH_EXCEEDED", entry.getKey(),
                            "Static concurrent control flow may require " + entry.getValue()
                            + " branch frames, exceeding the Durable limit of " + FrontierSnapshot.MAX_BRANCH_FRAMES)));
    }

    private int staticBranchDepth(String gatewayId, ProcessSemanticPlan semantics, StructuredControlFlowPlan structure,
            Map<String, Integer> depths, Set<String> visiting) {
        Integer known = depths.get(gatewayId);
        if (known != null) {
            return known;
        }
        if (!visiting.add(gatewayId)) {
            return FrontierSnapshot.MAX_BRANCH_FRAMES + 1;
        }
        GatewayPlan gateway = structure.requireGatewayPlan(gatewayId);
        int branches = semantics
            .requireNode(gatewayId)
            .outgoingTransitions()
            .stream()
            .mapToInt(transition -> regionBranchDepth(branchRegion(semantics, gateway, transition.targetId()), semantics,
                    structure, depths, visiting))
            .max()
            .orElse(0);
        if (gateway.isConcurrent()) {
            branches = Math.min(FrontierSnapshot.MAX_BRANCH_FRAMES + 1, branches + 1);
        }
        visiting.remove(gatewayId);
        // This frame is popped at convergence; later work belongs to the enclosing region.
        depths.put(gatewayId, branches);
        return branches;
    }

    private int regionBranchDepth(Iterable<String> nodeIds, ProcessSemanticPlan semantics,
            StructuredControlFlowPlan structure, Map<String, Integer> depths, Set<String> visiting) {
        int result = 0;
        for (String nodeId : nodeIds) {
            GatewayPlan nested = structure.getGatewayPlan(nodeId);
            if (nested != null && nested.isSplit()) {
                result = Math.max(result, staticBranchDepth(nodeId, semantics, structure, depths, visiting));
            }
            if (semantics.ownsScope(nodeId)) {
                result = Math.max(result, scopeBranchDepth(nodeId, semantics, structure, depths, visiting));
            } else if (parallelIteration(semantics.requireNode(nodeId))) {
                result = Math.max(result, 1);
            }
        }
        return result;
    }

    private int scopeBranchDepth(String scopeId, ProcessSemanticPlan semantics, StructuredControlFlowPlan structure,
            Map<String, Integer> depths, Set<String> visiting) {
        Integer known = depths.get(scopeId);
        if (known != null) {
            return known;
        }
        if (!visiting.add(scopeId)) {
            return FrontierSnapshot.MAX_BRANCH_FRAMES + 1;
        }
        int result = regionBranchDepth(semantics
                    .nodesInScope(scopeId)
                    .stream()
                    .map(ProcessSemanticPlan.NodePlan::id)
                    .toList(), semantics, structure, depths, visiting);
        if (parallelIteration(semantics.requireNode(scopeId))) {
            result = Math.min(FrontierSnapshot.MAX_BRANCH_FRAMES + 1, result + 1);
        }
        visiting.remove(scopeId);
        depths.put(scopeId, result);
        return result;
    }

    private static boolean parallelIteration(ProcessSemanticPlan.NodePlan node) {
        return node.iteration() instanceof IterationPlan.ForEach loop
                && loop.execution() == IterationPlan.Execution.PARALLEL;
    }

    private static int saturatingAdd(int left, int right) {
        return Math.min(ContinuationSnapshot.MAX_FRONTIERS + 1, left + right);
    }

    private static boolean listCompatible(String typeName) {
        try {
            return List.class.isAssignableFrom(DataTypes.getJavaClass(typeName));
        } catch (RuntimeException failure) {
            return false;
        }
    }

    private static boolean defaultPolicy(EffectiveInvocationPolicy policy) {
        return EffectiveInvocationPolicy.defaults().equals(policy);
    }

    private static DurableProcessEligibility.Problem problem(String code, String nodeId, String message) {
        return new DurableProcessEligibility.Problem(code, nodeId, Objects.toString(message, "Durable target rejected"));
    }
}
