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
package com.alibaba.compileflow.durable.runtime.codec;

import com.alibaba.compileflow.durable.runtime.state.DurableJsonFields;
import com.alibaba.compileflow.durable.api.validation.DurablePayload;
import com.alibaba.compileflow.engine.core.semantic.plan.AwaitPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.StateOutputBinding;
import com.alibaba.compileflow.durable.runtime.kernel.InvalidDurableStateException;
import com.alibaba.compileflow.durable.runtime.kernel.BranchFrame;
import com.alibaba.compileflow.durable.runtime.kernel.BranchActivation;
import com.alibaba.compileflow.durable.runtime.kernel.BoundaryKind;
import com.alibaba.compileflow.durable.runtime.kernel.ConcurrentBranchFrame;
import com.alibaba.compileflow.durable.runtime.kernel.ConcurrentFork;
import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.ForEachFrame;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierId;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.MultiInstanceBranchFrame;
import com.alibaba.compileflow.durable.runtime.kernel.MultiInstanceState;
import com.alibaba.compileflow.durable.runtime.kernel.ParallelForEachFrame;
import com.alibaba.compileflow.durable.runtime.kernel.ResumeDescriptor;
import com.alibaba.compileflow.durable.runtime.kernel.ResumeDescriptor.FrameDescriptor;
import com.alibaba.compileflow.durable.runtime.kernel.ResumeDescriptor.FrameKind;
import com.alibaba.compileflow.durable.runtime.kernel.ResumePoint;
import com.alibaba.compileflow.durable.runtime.kernel.ScopeFrame;
import com.alibaba.compileflow.durable.runtime.kernel.WhileFrame;
import com.alibaba.compileflow.durable.runtime.machine.DurableMachinePlan;
import com.alibaba.compileflow.durable.runtime.state.ProcessStateField;
import com.alibaba.compileflow.durable.runtime.state.ProcessStateSchema;
import com.alibaba.compileflow.engine.core.model.FlowModel;
import com.alibaba.compileflow.engine.core.model.Node;
import com.alibaba.compileflow.engine.core.model.NodeContainer;
import com.alibaba.compileflow.engine.core.model.action.Action;
import com.alibaba.compileflow.engine.core.model.action.HasAction;
import com.alibaba.compileflow.engine.core.model.action.ActionExecution;
import com.alibaba.compileflow.engine.core.semantic.plan.ActionPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.IterationPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessCallPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan;
import com.alibaba.compileflow.engine.core.type.DataTypeException;
import com.alibaba.compileflow.engine.core.type.DataTypes;
import java.lang.reflect.Array;
import java.lang.reflect.Modifier;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import tools.jackson.core.JsonParser;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.StreamWriteConstraints;
import tools.jackson.core.exc.InputCoercionException;
import tools.jackson.core.exc.StreamConstraintsException;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.core.json.JsonWriteFeature;
import tools.jackson.core.util.JsonParserDelegate;
import tools.jackson.databind.BeanDescription;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.DeserializationConfig;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.KeyDeserializer;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.cfg.EnumFeature;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.deser.ValueDeserializerModifier;
import tools.jackson.databind.exc.MismatchedInputException;
import tools.jackson.databind.ext.jdk8.OptionalDoubleDeserializer;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleDeserializers;
import tools.jackson.databind.module.SimpleKeyDeserializers;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.BigIntegerNode;
import tools.jackson.databind.node.BinaryNode;
import tools.jackson.databind.node.BooleanNode;
import tools.jackson.databind.node.DecimalNode;
import tools.jackson.databind.node.DoubleNode;
import tools.jackson.databind.node.FloatNode;
import tools.jackson.databind.node.IntNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.LongNode;
import tools.jackson.databind.node.NullNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.node.POJONode;
import tools.jackson.databind.node.ShortNode;
import tools.jackson.databind.node.StringNode;
import tools.jackson.databind.type.ArrayType;
import tools.jackson.databind.type.LogicalType;
import tools.jackson.databind.type.TypeFactory;

/**
 * Engine-owned typed JSON contract for a single immutable Process Definition.
 *
 * @author yusu
 */
public final class DurableValueSerializer {
    private static final int ABSOLUTE_MAX_BYTES = 4 * 1024 * 1024;
    private static final Set<Class<? extends JsonNode>> STANDARD_NODE_TYPES = Set.of(ObjectNode.class, ArrayNode.class,
            StringNode.class, BinaryNode.class, ShortNode.class, IntNode.class, LongNode.class, BigIntegerNode.class,
            FloatNode.class, DoubleNode.class, DecimalNode.class, BooleanNode.class, NullNode.class);
    private final ProcessStateSchema schema;
    private final Map<String, ResumeDescriptor> resumes;
    private final Map<String, JavaType> variableTypes;
    private final Map<String, JavaType> returnTypes;
    private final Map<String, List<JavaType>> frameTypes;
    private final Map<String, ActionPlan> actions;
    private final Map<String, AwaitPlan> waits;
    private final Map<String, DurableMachinePlan.Iteration> iterations;
    private final Map<String, DurableMachinePlan.Iteration.ForEach> parallelIterations;
    private final Map<String, JavaType> loopCollectionTypes;
    private final Map<String, JavaType> loopElementTypes;
    private final Map<String, Map<String, JavaType>> actionInputTypes;
    private final ObjectMapper mapper;
    private final Limits limits;
    private final ClassLoader classLoader;

    public DurableValueSerializer(DurableMachinePlan machinePlan) {
        this(machinePlan, Limits.defaults(), contextClassLoader());
    }

    public DurableValueSerializer(DurableMachinePlan machinePlan, Limits limits, ClassLoader classLoader) {
        DurableMachinePlan plan = Objects.requireNonNull(machinePlan, "machinePlan");
        this.schema = plan.stateSchema();
        this.resumes = plan.resumes();
        Map<String, ActionPlan> actionPlans = new LinkedHashMap<>();
        Map<String, AwaitPlan> waitPlans = new LinkedHashMap<>();
        plan.semanticPlan().getNodes().forEach((id, node) -> {
            if (node.operation() instanceof ActionPlan action) {
                actionPlans.put(id, action);
            } else if (node.operation() instanceof AwaitPlan await) {
                waitPlans.put(id, await);
            }
        });
        this.actions = Collections.unmodifiableMap(actionPlans);
        this.waits = Collections.unmodifiableMap(waitPlans);
        this.iterations = plan.iterations();
        Map<String, DurableMachinePlan.Iteration.ForEach> multiInstances = new LinkedHashMap<>();
        this.iterations.forEach((id, iteration) -> {
            if (iteration instanceof DurableMachinePlan.Iteration.ForEach loop
                    && loop.execution() == IterationPlan.Execution.PARALLEL) {
                multiInstances.put(id, loop);
            }
        });
        this.parallelIterations = Collections.unmodifiableMap(multiInstances);
        this.limits = Objects.requireNonNull(limits, "limits");
        ClassLoader loader = Objects.requireNonNull(classLoader, "classLoader");
        this.classLoader = loader;
        TypeFactory types = TypeFactory.createDefaultInstance().withClassLoader(loader);
        this.mapper = createMapper(limits, loader);
        this.variableTypes = resolveVariableTypes(types);
        Map<String, JavaType> returns = new LinkedHashMap<>();
        for (ProcessStateField field : schema.fields()) {
            if (plan.semanticPlan().getVariables().get(field.name()).role() == ProcessSemanticPlan.VariableRole.RETURN) {
                returns.put(field.name(), variableTypes.get(field.name()));
            }
        }
        this.returnTypes = Collections.unmodifiableMap(returns);
        LoopTypes loopTypes = resolveLoopTypes(types);
        this.loopCollectionTypes = loopTypes.collections();
        this.loopElementTypes = loopTypes.elements();
        validateParallelLoopTypes(types);
        this.frameTypes = resolveFrameTypes(types);
        this.actionInputTypes = resolveActionInputTypes(types);
    }

    private static ObjectMapper createMapper(Limits limits, ClassLoader loader) {
        TypeFactory types = TypeFactory.createDefaultInstance().withClassLoader(loader);
        JsonFactory factory = JsonFactory
            .builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .disable(JsonWriteFeature.WRITE_NAN_AS_STRINGS)
            .streamReadConstraints(StreamReadConstraints
                .builder()
                .maxDocumentLength(limits.maxBytes())
                .maxNestingDepth(limits.maxDepth())
                .maxTokenCount(limits.maxTokens())
                .maxStringLength(limits.maxStringBytes())
                .maxNameLength(limits.maxNameBytes())
                .maxNumberLength(limits.maxNumberCharacters())
                .build())
            .streamWriteConstraints(StreamWriteConstraints.builder().maxNestingDepth(limits.maxDepth()).build())
            .build();
        SimpleModule typedValues =
                new SimpleModule("durable-values").setDeserializerModifier(new ValueDeserializerModifier() {
            @Override
            public ValueDeserializer<?> modifyDeserializer(DeserializationConfig config,
                    BeanDescription.Supplier description, ValueDeserializer<?> deserializer) {
                Class<?> type = deserializer.handledType();
                return type == Float.class || type == float.class || type == Double.class || type == double.class
                        ? new FiniteFloatingPointDeserializer(deserializer)
                        : deserializer;
            }

            @Override
            public ValueDeserializer<?> modifyArrayDeserializer(DeserializationConfig config, ArrayType type,
                    BeanDescription.Supplier description, ValueDeserializer<?> deserializer) {
                Class<?> raw = type.getRawClass();
                return raw == float[].class || raw == double[].class
                        ? new FiniteFloatingPointDeserializer(deserializer)
                        : deserializer;
            }
        });
        // The default OptionalDouble factory bypasses deserializer modifiers.
        typedValues.setDeserializers(
                new SimpleDeserializers(Map.of(OptionalDouble.class,
                        new FiniteFloatingPointDeserializer(new OptionalDoubleDeserializer()))));
        typedValues.setKeyDeserializers(new SimpleKeyDeserializers() {
            @Override
            public KeyDeserializer findKeyDeserializer(JavaType type, DeserializationConfig config,
                    BeanDescription.Supplier description) {
                requireStringMapKey(type);
                return null;
            }
        });
        return JsonMapper
            .builder(factory)
            .nodeFactory(StrictJsonNodeFactory.INSTANCE)
            .addModule(typedValues)
            .typeFactory(types)
            .disable(MapperFeature.USE_ANNOTATIONS)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .withCoercionConfig(LogicalType.Textual, coercion -> {
                coercion.setCoercion(CoercionInputShape.Integer, CoercionAction.Fail);
                coercion.setCoercion(CoercionInputShape.Float, CoercionAction.Fail);
                coercion.setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail);
            })
            .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
            .disable(JsonNodeFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .enable(JsonNodeFeature.WRITE_PROPERTIES_SORTED)
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .enable(DeserializationFeature.FAIL_ON_INVALID_SUBTYPE)
            .enable(EnumFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .enable(SerializationFeature.FAIL_ON_EMPTY_BEANS)
            .enable(SerializationFeature.FAIL_ON_SELF_REFERENCES)
            // Sort only the validated JSON tree; sorting raw Maps can collapse duplicate text keys.
            .disable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .build();
    }

    /**
     * A read-only terminal-result view. It resolves only declared return types and shares the
     * same strict JSON parser and typed decoder as the full execution-value serializer.
     */
    public static final class ProcessResultReader {
        private final ProcessStateSchema schema;
        private final Map<String, JavaType> types;
        private final ObjectMapper mapper;
        private final Limits limits;

        private ProcessResultReader(FlowModel<?> model, Limits limits, ClassLoader loader) {
            this.limits = Objects.requireNonNull(limits, "limits");
            this.mapper = createMapper(limits, Objects.requireNonNull(loader, "classLoader"));
            this.schema = new ProcessStateSchema(model
                .getReturnVariables()
                .stream()
                .map(variable -> new ProcessStateField(variable.getName(), variable.getDataType(), true, false))
                .toList());
            TypeFactory factory = TypeFactory.createDefaultInstance().withClassLoader(loader);
            Map<String, JavaType> resolved = new LinkedHashMap<>();
            for (ProcessStateField field : schema.fields()) {
                resolved.put(field.name(),
                        requirePortableType(mapper, resolveDeclaredType(factory, field.declaredType(), loader)));
            }
            this.types = Collections.unmodifiableMap(resolved);
        }

        public Map<String, Object> decode(byte[] source) {
            return decodeProcessValues(mapper, limits, schema, types, source, "Process result");
        }
    }

    public static ProcessResultReader processResultReader(FlowModel<?> model, Limits limits, ClassLoader classLoader) {
        return new ProcessResultReader(Objects.requireNonNull(model, "model"), limits, classLoader);
    }

    /**
     * Input-only access to the first definition's typed start contract.
     */
    public static final class ProcessInputCodec {
        private final ObjectMapper mapper;
        private final Limits limits;
        private final Map<String, JavaType> types;
        private final ProcessStateSchema schema;

        private ProcessInputCodec(FlowModel<?> model, Limits limits, ClassLoader loader) {
            this.limits = Objects.requireNonNull(limits, "limits");
            this.mapper = createMapper(limits, Objects.requireNonNull(loader, "classLoader"));
            this.schema = new ProcessStateSchema(model
                .getVariables()
                .stream()
                .map(variable -> new ProcessStateField(variable.getName(), variable.getDataType(), true,
                        "param".equals(variable.getInOutType())))
                .toList());
            TypeFactory factory = TypeFactory.createDefaultInstance().withClassLoader(loader);
            Map<String, JavaType> resolved = new LinkedHashMap<>();
            model
                .getParameterVariables()
                .forEach(variable -> resolved.put(variable.getName(),
                        requirePortableType(mapper, resolveDeclaredType(factory, variable.getDataType(), loader))));
            this.types = Collections.unmodifiableMap(resolved);
        }

        /**
         * Encodes each supplied value once; omitted fields remain absent.
         */
        public byte[] encode(Map<String, ?> input) {
            ObjectNode encoded = encodeInitialProcessVariables(mapper, limits, schema, types,
                    input == null ? Map.of() : input, "Start input");
            return writeBounded(mapper, limits, encoded, "Start input");
        }

        ObjectMapper jsonMappingPolicy() {
            return mapper;
        }

        Map<String, JavaType> requestInputTypes() {
            return types;
        }
    }

    public static ProcessInputCodec processInputCodec(FlowModel<?> model, Limits limits, ClassLoader classLoader) {
        return new ProcessInputCodec(Objects.requireNonNull(model, "model"), limits, classLoader);
    }

    /**
     * Output-only access to one persisted Effect's result contract. Admission has already
     * validated the definition; settlement needs neither unrelated value types nor execution.
     */
    public static final class EffectOutputCodec {
        private final ObjectMapper mapper;
        private final Limits limits;
        private final Map<String, JavaType> types;
        private final ProcessStateSchema schema;

        private EffectOutputCodec(FlowModel<?> model, String elementId, Limits limits, ClassLoader loader) {
            this.limits = Objects.requireNonNull(limits, "limits");
            this.mapper = createMapper(limits, Objects.requireNonNull(loader, "classLoader"));
            this.schema = new ProcessStateSchema(model
                .getVariables()
                .stream()
                .map(variable -> new ProcessStateField(variable.getName(), variable.getDataType(), true,
                        "param".equals(variable.getInOutType())))
                .toList());
            Action action = requireEffectAction(model, elementId);
            if (action.getOutputMappings().size() > 1) {
                throw invalid("Effect Action must declare at most one output mapping", null);
            }
            if (action.getOutputMappings().isEmpty()) {
                this.types = Map.of();
            } else {
                ProcessStateField field = schema.requireField(action.getOutputMappings().get(0).getTarget());
                TypeFactory factory = TypeFactory.createDefaultInstance().withClassLoader(loader);
                this.types = Map.of(field.name(),
                        requirePortableType(mapper, resolveDeclaredType(factory, field.declaredType(), loader)));
            }
        }

        public byte[] encode(Map<String, ?> output) {
            return encodeTypedOutput(mapper, limits, schema, types, output, "Effect output");
        }

        ObjectMapper jsonMappingPolicy() {
            return mapper;
        }

        Map<String, JavaType> requestResultTypes() {
            return types;
        }

        private static Action requireEffectAction(FlowModel<?> model, String elementId) {
            Action action = null;
            boolean found = false;
            ArrayDeque<NodeContainer<?>> pending = new ArrayDeque<>();
            pending.add(model);
            while (!pending.isEmpty()) {
                for (Node node : pending.removeFirst().getAllNodes()) {
                    if (elementId.equals(node.getId())) {
                        if (found) {
                            throw invalid("Effect element is ambiguous in the exact Process Definition: " + elementId,
                                    null);
                        }
                        found = true;
                        action = node instanceof HasAction owner ? owner.getAction() : null;
                    }
                    if (node instanceof NodeContainer<?> nested) {
                        pending.addLast(nested);
                    }
                }
            }
            if (action == null || action.getExecution() != ActionExecution.EFFECT) {
                throw invalid("Effect Action is absent from the exact Process Definition: " + elementId, null);
            }
            return action;
        }
    }

    public static EffectOutputCodec effectOutputCodec(FlowModel<?> model, String elementId, Limits limits,
            ClassLoader classLoader) {
        return new EffectOutputCodec(Objects.requireNonNull(model, "model"),
                Objects.requireNonNull(elementId, "elementId"), limits, classLoader);
    }

    /**
     * Captures the same typed input representation used in an initial frontier.
     */
    public byte[] encodeInput(Map<String, Object> input) {
        return writeBounded(encodeInitialProcessVariables(input, "Start input"), "Start input");
    }

    /**
     * Embeds the already validated input snapshot without materializing application objects again.
     */
    public byte[] encodeStart(byte[] inputSnapshot) {
        JsonNode input = readTree(Objects.requireNonNull(inputSnapshot, "inputSnapshot"));
        if (!input.isObject() || inputSnapshot.length > limits.maxBytes()) {
            throw invalid("Start input snapshot must be a bounded object", null);
        }
        ObjectNode frontier = encodeFrontier(ContinuationSnapshot.start(Map.of()).onlyFrontier(), null, Map.of());
        // Replace the empty structural placeholder explicitly; never encode the input twice.
        frontier.remove("variables");
        frontier.set("variables", input);
        ObjectNode root = mapper.createObjectNode();
        root.putArray("forks");
        root.putArray("frontiers").add(frontier);
        return writeBounded(root, "ContinuationSnapshot");
    }

    ObjectMapper jsonMappingPolicy() {
        return mapper;
    }

    Map<String, JavaType> requestInputTypes() {
        Map<String, JavaType> types = new LinkedHashMap<>();
        for (ProcessStateField field : schema.fields()) {
            if (field.startInput()) {
                types.put(field.name(), variableTypes.get(field.name()));
            }
        }
        return types;
    }

    Map<String, JavaType> requestEffectResultTypes(String elementId) {
        return actionOutputTypes(requireEffectAction(elementId));
    }

    private Map<String, JavaType> actionOutputTypes(ActionPlan action) {
        return action.output() == null
                ? Map.of()
                : Map.of(action.output().target(), variableTypes.get(action.output().target()));
    }

    public byte[] encodeEffectInput(String elementId, Map<String, Object> input) {
        requireEffectAction(elementId);
        Map<String, JavaType> types = actionInputTypes.get(elementId);
        Map<String, Object> values = encodingValues(input, "input");
        if (!values.keySet().equals(types.keySet())) {
            throw invalid("Effect input does not match the exact Action contract", null);
        }
        ObjectNode root = mapper.createObjectNode();
        for (Map.Entry<String, JavaType> field : types.entrySet()) {
            root.set(field.getKey(),
                    toTree(values.get(field.getKey()), field.getValue(), "Effect input " + field.getKey()));
        }
        return writeBounded(root, "Effect input");
    }

    public Map<String, Object> decodeEffectInput(String elementId, byte[] source) {
        requireEffectAction(elementId);
        return decodeTypedObject(source, actionInputTypes.get(elementId), "Effect input");
    }

    /**
     * Creates an exact-type detached input graph before application Action code runs.
     * Mutable Process values must never be shared with an Action that can mutate them
     * without returning an explicit state update.
     */
    public Map<String, Object> detachActionInput(String elementId, Map<String, Object> input) {
        String actionId = Objects.requireNonNull(elementId, "elementId");
        if (!actions.containsKey(actionId)) {
            throw invalid("Action is absent from the exact Process Definition: " + actionId, null);
        }
        Map<String, JavaType> contract = actionInputTypes.get(actionId);
        Map<String, Object> values = encodingValues(input, "input");
        if (!values.keySet().equals(contract.keySet())) {
            throw invalid("Action input does not match the exact Action contract", null);
        }
        ObjectNode root = mapper.createObjectNode();
        for (Map.Entry<String, JavaType> field : contract.entrySet()) {
            root.set(field.getKey(),
                    toTree(values.get(field.getKey()), field.getValue(), "Action input " + field.getKey()));
        }
        LinkedHashMap<String, Object> detached = new LinkedHashMap<>();
        for (Map.Entry<String, JavaType> field : contract.entrySet()) {
            detached.put(field.getKey(),
                    fromTree(root.get(field.getKey()), field.getValue(), "Action input " + field.getKey()));
        }
        return Collections.unmodifiableMap(detached);
    }

    /**
     * Encodes the complete, closed business result of one exact Wait before it commits.
     * The encoded keys are the declared source fields, not Process variable names.
     */
    public byte[] encodeWaitPayload(String elementId, Map<String, ?> payload) {
        AwaitPlan await = requireWait(elementId);
        Map<String, ?> values = encodingValues(payload, "payload");
        Map<String, JavaType> contract = waitOutputTypes(await);
        if (!values.keySet().equals(contract.keySet())) {
            throw invalid("Wait payload does not match the exact Wait output contract", null);
        }
        ObjectNode root = mapper.createObjectNode();
        for (StateOutputBinding output : await.outputs()) {
            requireNullableProcessValue(output.target(), values.get(output.source()));
        }
        for (String name : new TreeSet<>(contract.keySet())) {
            root.set(name, toTree(values.get(name), contract.get(name), "Wait payload " + name));
        }
        return writeBounded(root, "Wait payload");
    }

    /**
     * Restores a committed Wait payload using the same exact boundary contract as admission.
     */
    public Map<String, Object> decodeWaitPayload(String elementId, byte[] source) {
        AwaitPlan await = requireWait(elementId);
        Map<String, Object> values = decodeTypedObject(source, waitOutputTypes(await), "Wait payload");
        for (StateOutputBinding output : await.outputs()) {
            requireNullableProcessValue(output.target(), values.get(output.source()));
        }
        return values;
    }

    private AwaitPlan requireWait(String elementId) {
        AwaitPlan await = waits.get(elementId);
        if (await == null) {
            throw invalid("Wait is absent from the exact Process Definition: " + elementId, null);
        }
        return await;
    }

    private Map<String, JavaType> waitOutputTypes(AwaitPlan await) {
        Map<String, JavaType> contract = new LinkedHashMap<>();
        for (StateOutputBinding output : await.outputs()) {
            ProcessStateField field = schema.requireField(output.target());
            JavaType targetType = variableTypes.get(field.name());
            if (!field.declaredType().equals(output.targetType())) {
                throw invalid("Wait output type differs from its Process variable", null);
            }
            contract.put(output.source(), targetType);
        }
        return Collections.unmodifiableMap(contract);
    }

    private static Map<String, Object> decodeProcessValues(ObjectMapper mapper, Limits limits, ProcessStateSchema schema,
            Map<String, JavaType> variableTypes, byte[] source, String location) {
        byte[] bytes = Objects.requireNonNull(source, "source").clone();
        if (bytes.length == 0 || bytes.length > limits.maxBytes()) {
            throw invalid(location + " byte length is invalid", null);
        }
        try {
            JsonNode parsed = readTree(mapper, bytes);
            if (parsed == null || !parsed.isObject()) {
                throw invalid(location + " root must be an object", null);
            }
            ObjectNode root = parsed.asObject();
            requireExactProperties(root, variableTypes.keySet(), location);
            rejectUnsafeTree(root);
            LinkedHashMap<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<String, JsonNode> property : root.properties()) {
                String name = property.getKey();
                ProcessStateField field = schema.requireField(name);
                Object value = fromTree(mapper, property.getValue(), variableTypes.get(name), location + " " + name);
                if (value == null && !field.nullable()) {
                    throw invalid("Process variable is not nullable: " + name, null);
                }
                result.put(name, value);
            }
            return Collections.unmodifiableMap(result);
        } catch (RuntimeException failure) {
            if (failure instanceof IllegalArgumentException illegal) {
                throw illegal;
            }
            throw invalid(location + " decoding failed", failure);
        } catch (Exception failure) {
            throw invalid(location + " decoding failed", failure);
        }
    }

    public byte[] encodeEffectOutput(String elementId, Map<String, ?> output) {
        return encodeTypedOutput(mapper, limits, schema, requestEffectResultTypes(elementId), output, "Effect output");
    }

    /**
     * Detaches a replayable Action's declared output update before applying it to Process state.
     */
    public Map<String, Object> detachReplayableOutput(String elementId, Map<String, Object> output) {
        ActionPlan action = actions.get(elementId);
        if (action == null || action.execution() != ActionExecution.REPLAYABLE) {
            throw invalid("Replayable Action is absent from the exact Process Definition: " + elementId, null);
        }
        Map<String, JavaType> contract = actionOutputTypes(action);
        byte[] encoded = encodeTypedOutput(mapper, limits, schema, contract, output, "Action output");
        return decodeProcessValues(mapper, limits, schema, contract, encoded, "Action output");
    }

    private static byte[] encodeTypedOutput(ObjectMapper mapper, Limits limits, ProcessStateSchema schema,
            Map<String, JavaType> contract, Map<String, ?> output, String location) {
        Map<String, ?> values = encodingValues(output, location);
        if (!values.keySet().equals(contract.keySet())) {
            throw invalid(location + " does not match the exact output contract", null);
        }
        ObjectNode root = mapper.createObjectNode();
        for (Map.Entry<String, JavaType> field : contract.entrySet()) {
            requireNullableProcessValue(schema, field.getKey(), values.get(field.getKey()));
            root.set(field.getKey(),
                    toTree(mapper, limits, values.get(field.getKey()), field.getValue(), location + " " + field.getKey()));
        }
        return writeBounded(mapper, limits, root, location);
    }

    public byte[] encodeProcessResult(Map<String, Object> output) {
        return encodeTypedOutput(mapper, limits, schema, returnTypes, output, "Process result");
    }

    /**
     * Decodes a terminal Process result against its exact return-field contract.
     */
    public Map<String, Object> decodeProcessResult(byte[] source) {
        return decodeProcessValues(mapper, limits, schema, returnTypes, source, "Process result");
    }

    public Map<String, Object> decodeEffectOutput(String elementId, byte[] source) {
        return decodeProcessValues(mapper, limits, schema, requestEffectResultTypes(elementId), source, "Effect output");
    }

    public byte[] encode(ContinuationSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        try {
            ObjectNode root = mapper.createObjectNode();
            ArrayNode encodedForks = root.putArray("forks");
            Map<ConcurrentFork, Integer> forkIds = new IdentityHashMap<>();
            for (FrontierSnapshot frontier : snapshot.frontiers()) {
                for (BranchFrame branch : frontier.branchFrames()) {
                    if (branch instanceof ConcurrentBranchFrame concurrent && !forkIds.containsKey(concurrent.fork())) {
                        forkIds.put(concurrent.fork(), encodedForks.size());
                        encodedForks.add(encodeFork(concurrent.fork()));
                    }
                }
            }
            ArrayNode encodedFrontiers = root.putArray("frontiers");
            Map<FrontierId, FrontierSnapshot> byId = new LinkedHashMap<>();
            snapshot
                .frontiers()
                .forEach(frontier -> byId.put(frontier.frontierId(), frontier));
            for (FrontierSnapshot frontier : snapshot.frontiers()) {
                Map<String, Object> baseline = frontierBaseline(frontier.branchFrames(), byId);
                encodedFrontiers.add(encodeFrontier(frontier, baseline, forkIds));
            }
            return writeBounded(root, "ContinuationSnapshot");
        } catch (RuntimeException failure) {
            if (failure instanceof IllegalArgumentException illegal) {
                throw illegal;
            }
            throw invalid("ContinuationSnapshot encoding failed", failure);
        } catch (Exception failure) {
            throw invalid("ContinuationSnapshot encoding failed", failure);
        }
    }

    public ContinuationSnapshot decode(byte[] source) {
        byte[] encoded = Objects.requireNonNull(source, "source").clone();
        if (encoded.length == 0 || encoded.length > limits.maxBytes()) {
            throw invalid("ContinuationSnapshot byte length is invalid", null);
        }
        try {
            JsonNode parsed = readTree(encoded);
            if (parsed == null || !parsed.isObject()) {
                throw invalid("ContinuationSnapshot root must be an object", null);
            }
            ObjectNode root = parsed.asObject();
            requireExactProperties(root, Set.of("forks", "frontiers"), "continuation");
            rejectUnsafeTree(root);
            JsonNode frontiersNode = root.get("frontiers");
            if (frontiersNode == null || !frontiersNode.isArray() || frontiersNode.isEmpty()) {
                throw invalid("ContinuationSnapshot frontiers must be a non-empty array", null);
            }
            if (frontiersNode.size() > ContinuationSnapshot.MAX_FRONTIERS) {
                throw invalid("ContinuationSnapshot contains too many frontiers", null);
            }
            List<JsonNode> encodedFrontiers = new ArrayList<>(frontiersNode.size());
            frontiersNode.forEach(encodedFrontiers::add);
            List<JsonNode> dependencyOrder =
                    encodedFrontiers
                .stream()
                .sorted(Comparator.comparingInt(DurableValueSerializer::branchDepth))
                .toList();
            Map<FrontierId, FrontierSnapshot> decoded = new LinkedHashMap<>();
            List<ConcurrentFork> forks = decodeForks(root.get("forks"));
            Set<Integer> referencedForks = new HashSet<>();
            for (JsonNode frontier : dependencyOrder) {
                FrontierSnapshot restored = decodeFrontier(frontier, decoded, forks, referencedForks);
                if (decoded.putIfAbsent(restored.frontierId(), restored) != null) {
                    throw invalid("ContinuationSnapshot contains duplicate frontier identities", null);
                }
            }
            if (referencedForks.size() != forks.size()) {
                throw invalid("Continuation contains an unreferenced concurrent fork", null);
            }
            List<FrontierSnapshot> frontiers = encodedFrontiers
                .stream()
                .map(frontier -> decoded.get(structural(() -> new FrontierId(text(frontier.asObject(), "id")))))
                .toList();
            return structural(() -> new ContinuationSnapshot(frontiers));
        } catch (RuntimeException failure) {
            if (failure instanceof IllegalArgumentException illegal) {
                throw illegal;
            }
            throw invalid("ContinuationSnapshot decoding failed", failure);
        } catch (Exception failure) {
            throw invalid("ContinuationSnapshot decoding failed", failure);
        }
    }

    private static int branchDepth(JsonNode frontier) {
        if (frontier == null || !frontier.isObject()) {
            return Integer.MAX_VALUE;
        }
        JsonNode branches = frontier.get("branches");
        return branches != null && branches.isArray() ? branches.size() : Integer.MAX_VALUE;
    }

    private ObjectNode encodeFork(ConcurrentFork fork) {
        ObjectNode encoded = mapper.createObjectNode();
        encoded.put("parentId", fork.parentFrontierId().value());
        encoded.put("splitId", fork.splitId());
        encoded.put("joinId", fork.joinId());
        encoded.set("baseline", encodeProcessVariables(fork.baselineVariables(), "fork baseline"));
        ArrayNode selected = encoded.putArray("selected");
        for (BranchActivation activation : fork.selectedActivations()) {
            ObjectNode branch = selected.addObject();
            branch.put("ordinal", activation.ordinal());
            branch.put("branchStartId", activation.branchStartId());
        }
        return encoded;
    }

    private List<ConcurrentFork> decodeForks(JsonNode source) {
        if (source == null || !source.isArray()
                || source.size() > ContinuationSnapshot.MAX_FRONTIERS * FrontierSnapshot.MAX_BRANCH_FRAMES) {
            throw invalid("Continuation concurrent forks must be a bounded array", null);
        }
        List<ConcurrentFork> forks = new ArrayList<>(source.size());
        Set<ForkCoordinate> coordinates = new HashSet<>();
        for (JsonNode node : source) {
            if (node == null || !node.isObject()) {
                throw invalid("Concurrent fork must be an object", null);
            }
            ObjectNode encoded = node.asObject();
            requireExactProperties(encoded, Set.of("parentId", "splitId", "joinId", "baseline", "selected"),
                    "concurrent fork");
            FrontierId parent = structural(() -> new FrontierId(text(encoded, "parentId")));
            String splitId = text(encoded, "splitId");
            String joinId = text(encoded, "joinId");
            if (!coordinates.add(new ForkCoordinate(parent, splitId))) {
                throw invalid("Concurrent fork coordinates must be unique", null);
            }
            JsonNode selectedNode = encoded.get("selected");
            if (!selectedNode.isArray() || selectedNode.isEmpty()
                    || selectedNode.size() > ContinuationSnapshot.MAX_FRONTIERS) {
                throw invalid("Concurrent selected branches must be a bounded non-empty array", null);
            }
            Set<BranchActivation> selected = new LinkedHashSet<>();
            for (JsonNode selectedBranch : selectedNode) {
                if (!selectedBranch.isObject()) {
                    throw invalid("Concurrent selected branches must be activation objects", null);
                }
                ObjectNode activationNode = selectedBranch.asObject();
                requireExactProperties(activationNode, Set.of("ordinal", "branchStartId"), "selected branch activation");
                BranchActivation activation = structural(() -> new BranchActivation(integer(activationNode, "ordinal"),
                        text(activationNode, "branchStartId")));
                if (!selected.add(activation)) {
                    throw invalid("Concurrent selected branch activations must be unique", null);
                }
            }
            Map<String, Object> baseline = decodeProcessVariables(encoded.get("baseline"), "fork baseline");
            forks.add(structural(() -> new ConcurrentFork(parent, splitId, joinId, baseline, selected)));
        }
        return List.copyOf(forks);
    }

    private record ForkCoordinate(FrontierId parentId, String splitId) {}

    private ObjectNode encodeFrontier(FrontierSnapshot frontier, Map<String, Object> baseline,
            Map<ConcurrentFork, Integer> forkIds) {
        ResumeDescriptor resume = requireResume(frontier.resumePoint());
        requireFrames(frontier.scopeFrames(), resume);
        ObjectNode encoded = mapper.createObjectNode();
        encoded.put("id", frontier.frontierId().value());
        encoded.put("resumeKind", frontier.resumePoint().kind().name());
        if (frontier.resumePoint().elementId() == null) {
            encoded.putNull("resumeElement");
        } else {
            encoded.put("resumeElement", frontier.resumePoint().elementId());
        }
        encoded.set("variables",
                baseline != null
                ? encodeProcessVariableDelta(frontier.variables(), baseline)
                : frontier.resumePoint().isStart()
                ? encodeInitialProcessVariables(frontier.variables(), "initial frontier variables")
                : encodeProcessVariables(frontier.variables(), "frontier variables"));
        ArrayNode encodedScopes = encoded.putArray("scopes");
        for (int index = 0; index < frontier.scopeFrames().size(); index++) {
            encodedScopes.add(
                    encodeFrame(frontier.scopeFrames().get(index), resume.expectedFramePath().get(index),
                            frameTypes.get(frontier.resumePoint().key()).get(index)));
        }
        ArrayNode encodedBranches = encoded.putArray("branches");
        for (BranchFrame branch : frontier.branchFrames()) {
            ObjectNode encodedBranch = encodedBranches.addObject();
            if (branch instanceof MultiInstanceBranchFrame iteration) {
                encodedBranch.put("kind", "MULTI_INSTANCE");
                encodedBranch.put("parentId", iteration.parentFrontierId().value());
                encodedBranch.put("loopId", iteration.loopId());
                encodedBranch.put("index", iteration.index());
                continue;
            }
            ConcurrentBranchFrame concurrent = (ConcurrentBranchFrame) branch;
            encodedBranch.put("kind", "CONCURRENT");
            encodedBranch.put("fork", Objects.requireNonNull(forkIds.get(concurrent.fork()), "concurrent fork index"));
            encodedBranch.put("branchOrdinal", concurrent.activation().ordinal());
            encodedBranch.put("branchStartId", concurrent.activation().branchStartId());
            ArrayNode writes = encodedBranch.putArray("writes");
            for (String variable : concurrent.writtenVariables()) {
                schema.requireField(variable);
                writes.add(variable);
            }
        }
        MultiInstanceState controller = frontier.multiInstanceController();
        if (controller == null) {
            encoded.putNull("multiInstance");
        } else {
            DurableMachinePlan.Iteration.ForEach loop = requireParallelIteration(controller.loopId());
            if (controller.totalIterations() > limits.maxCollectionEntries()) {
                throw new DurableEncodingLimitException(
                        "Parallel foreach iteration count exceeds the persistence limit");
            }
            ObjectNode multi = encoded.putObject("multiInstance");
            multi.put("loopId", controller.loopId());
            multi.put("nextIndex", controller.nextIndex());
            multi.put("totalIterations", controller.totalIterations());
            ArrayNode results = multi.putArray("results");
            JavaType resultType = variableTypes.get(loop.outputSourceVariable());
            for (Object result : controller.resultsForEncoding()) {
                results.add(
                        resultType == null ? mapper.nullNode() : toTree(result, resultType, "parallel foreach result"));
            }
            ArrayNode active = multi.putArray("active");
            controller.activeIndices().forEach(active::add);
            multi.put("completedCount", controller.completedCount());
        }
        return encoded;
    }

    private FrontierSnapshot decodeFrontier(JsonNode source, Map<FrontierId, FrontierSnapshot> decodedFrontiers,
            List<ConcurrentFork> forks, Set<Integer> referencedForks) {
        if (source == null || !source.isObject()) {
            throw invalid("Continuation frontier must be an object", null);
        }
        ObjectNode encoded = source.asObject();
        Set<String> expected =
                Set.of("id", "resumeKind", "resumeElement", "variables", "scopes", "branches", "multiInstance");
        Set<String> actual = new LinkedHashSet<>();
        encoded
            .properties()
            .forEach(entry -> actual.add(entry.getKey()));
        if (!actual.equals(expected)) {
            throw invalid("frontier properties do not match the persisted contract", null);
        }
        FrontierId frontierId = structural(() -> new FrontierId(text(encoded, "id")));
        ResumePoint position = decodeResumePoint(encoded);
        ResumeDescriptor resume = requireResume(position);
        List<BranchFrame> branches = decodeBranchFrames(encoded.get("branches"), forks, referencedForks);
        Map<String, Object> baseline = frontierBaseline(branches, decodedFrontiers);
        Map<String, Object> variables = baseline != null
                ? decodeProcessVariableDelta(encoded.get("variables"), baseline)
                : position.isStart()
                ? decodeInitialProcessVariables(encoded.get("variables"), "initial frontier variables")
                : decodeProcessVariables(encoded.get("variables"), "frontier variables");
        JsonNode scopesNode = encoded.get("scopes");
        if (scopesNode == null || !scopesNode.isArray()) {
            throw invalid("Continuation frontier scopes must be an array", null);
        }
        ArrayNode sourceScopes = scopesNode.asArray();
        int expectedFrames = resume == null ? 0 : resume.expectedFramePath().size();
        if (sourceScopes.size() != expectedFrames) {
            throw invalid("Scope-frame depth does not match ResumePoint", null);
        }
        List<ScopeFrame> scopes = new ArrayList<>(expectedFrames);
        for (int index = 0; index < expectedFrames; index++) {
            scopes.add(
                    decodeFrame(sourceScopes.get(index), resume.expectedFramePath().get(index),
                            frameTypes.get(position.key()).get(index)));
        }
        MultiInstanceState controller = null;
        JsonNode multiNode = encoded.get("multiInstance");
        if (multiNode != null && !multiNode.isNull()) {
            controller = decodeMultiInstance(multiNode, position);
        }
        return new FrontierSnapshot(frontierId, position, variables, scopes, branches, controller);
    }

    private List<BranchFrame> decodeBranchFrames(JsonNode branchesNode, List<ConcurrentFork> forks,
            Set<Integer> referencedForks) {
        if (branchesNode == null || !branchesNode.isArray() || branchesNode.size() > FrontierSnapshot.MAX_BRANCH_FRAMES) {
            throw invalid("Continuation frontier branch ancestry is invalid", null);
        }
        List<BranchFrame> branches = new ArrayList<>(branchesNode.size());
        for (JsonNode branchNode : branchesNode) {
            if (branchNode == null || !branchNode.isObject()) {
                throw invalid("Concurrent branch frame must be an object", null);
            }
            ObjectNode branch = branchNode.asObject();
            String branchKind = text(branch, "kind");
            if ("MULTI_INSTANCE".equals(branchKind)) {
                requireExactProperties(branch, Set.of("kind", "parentId", "loopId", "index"),
                        "multi-instance branch frame");
                branches.add(
                        structural(() -> new MultiInstanceBranchFrame(new FrontierId(text(branch, "parentId")),
                                text(branch, "loopId"), integer(branch, "index"))));
                continue;
            }
            if (!"CONCURRENT".equals(branchKind)) {
                throw invalid("Branch frame kind is not supported", null);
            }
            requireExactProperties(branch, Set.of("kind", "fork", "branchOrdinal", "branchStartId", "writes"),
                    "concurrent branch frame");
            int forkIndex = integer(branch, "fork");
            if (forkIndex < 0 || forkIndex >= forks.size()) {
                throw invalid("Concurrent branch references an unknown fork", null);
            }
            ConcurrentFork fork = forks.get(forkIndex);
            referencedForks.add(forkIndex);
            JsonNode writesNode = branch.get("writes");
            if (writesNode == null || !writesNode.isArray()) {
                throw invalid("Concurrent branch writes must be an array", null);
            }
            LinkedHashSet<String> writes = new LinkedHashSet<>();
            for (JsonNode write : writesNode) {
                if (!write.isString() || !writes.add(write.stringValue())) {
                    throw invalid("Concurrent branch writes must be unique text values", null);
                }
                structural(() -> schema.requireField(write.stringValue()));
            }
            BranchActivation activation =
                    structural(() -> new BranchActivation(integer(branch, "branchOrdinal"),
                    text(branch, "branchStartId")));
            branches.add(structural(() -> new ConcurrentBranchFrame(fork, activation, writes)));
        }
        return List.copyOf(branches);
    }

    private MultiInstanceState decodeMultiInstance(JsonNode source, ResumePoint position) {
        if (!source.isObject()) {
            throw invalid("Parallel foreach controller must be an object or null", null);
        }
        ObjectNode multi = source.asObject();
        requireExactProperties(multi,
                Set.of("loopId", "nextIndex", "totalIterations", "results", "active", "completedCount"),
                "parallel foreach controller");
        String loopId = text(multi, "loopId");
        DurableMachinePlan.Iteration.ForEach loop = requireParallelIteration(loopId);
        if (!position.equals(ResumePoint.beforeElement(loopId))) {
            throw invalid("Parallel foreach controller coordinate does not match the Process Definition", null);
        }
        int totalIterations = integer(multi, "totalIterations");
        JsonNode resultsNode = multi.get("results");
        int expectedResults = loop.outputSourceVariable() == null ? 0 : totalIterations;
        if (totalIterations <= 0 || totalIterations > limits.maxCollectionEntries() || !resultsNode.isArray()
                || resultsNode.size() != expectedResults) {
            throw invalid("Parallel foreach iteration count/result slots are invalid", null);
        }
        List<Object> results = new ArrayList<>(resultsNode.size());
        JavaType resultType = variableTypes.get(loop.outputSourceVariable());
        for (JsonNode result : resultsNode) {
            results.add(resultType == null ? null : fromTree(result, resultType, "parallel foreach result"));
        }
        return new MultiInstanceState(loopId, totalIterations, results,
                integerSet(multi.get("active"), "parallel active indices"), integer(multi, "completedCount"),
                integer(multi, "nextIndex"));
    }

    private Set<Integer> integerSet(JsonNode source, String location) {
        if (source == null || !source.isArray() || source.size() > limits.maxCollectionEntries()) {
            throw invalid(location + " must be a bounded array", null);
        }
        LinkedHashSet<Integer> values = new LinkedHashSet<>();
        for (JsonNode value : source) {
            if (!value.isIntegralNumber() || !value.canConvertToInt() || !values.add(value.intValue())) {
                throw invalid(location + " must contain unique integers", null);
            }
        }
        return values;
    }

    private DurableMachinePlan.Iteration.ForEach requireParallelIteration(String loopId) {
        DurableMachinePlan.Iteration.ForEach loop = parallelIterations.get(loopId);
        if (loop == null) {
            throw invalid("Parallel foreach loop is absent from the exact Process Definition: " + loopId, null);
        }
        return loop;
    }

    private DurableMachinePlan.Iteration.ForEach requireSequentialIteration(String loopId) {
        DurableMachinePlan.Iteration iteration = iterations.get(loopId);
        if (!(iteration instanceof DurableMachinePlan.Iteration.ForEach loop)
                || loop.execution() != IterationPlan.Execution.SEQUENTIAL) {
            throw invalid("Sequential foreach loop is absent from the exact Process Definition: " + loopId, null);
        }
        return loop;
    }

    private ResumePoint decodeResumePoint(ObjectNode root) {
        ResumePoint.Kind kind;
        try {
            kind = ResumePoint.Kind.valueOf(text(root, "resumeKind"));
        } catch (IllegalArgumentException invalidKind) {
            throw new InvalidDurableStateException("Continuation resumeKind is unsupported", invalidKind);
        }
        JsonNode elementNode = root.get("resumeElement");
        String elementId = null;
        if (elementNode != null && !elementNode.isNull()) {
            if (!elementNode.isString() || elementNode.stringValue().isBlank()) {
                throw invalid("Continuation resumeElement must be null or non-blank text", null);
            }
            elementId = elementNode.stringValue();
        }
        String restoredElementId = elementId;
        return structural(() -> new ResumePoint(kind, restoredElementId));
    }

    private ObjectNode encodeProcessVariables(Map<String, Object> source, String location) {
        Map<String, Object> variables = structural(() -> schema.validateCompleteState(source));
        ObjectNode encoded = mapper.createObjectNode();
        for (ProcessStateField field : schema.fields()) {
            Object value = variables.get(field.name());
            encoded.set(field.name(), toTree(value, variableTypes.get(field.name()), location + " " + field.name()));
        }
        return encoded;
    }

    private ObjectNode encodeProcessVariableDelta(Map<String, Object> source, Map<String, Object> baseline) {
        Map<String, Object> current = structural(() -> schema.validateCompleteState(source));
        Map<String, Object> parent = structural(() -> schema.validateCompleteState(baseline));
        ObjectNode encoded = mapper.createObjectNode();
        for (ProcessStateField field : schema.fields()) {
            Object value = current.get(field.name());
            Object baselineValue = parent.get(field.name());
            if (value == baselineValue) {
                continue;
            }
            JavaType type = variableTypes.get(field.name());
            JsonNode currentTree = toTree(value, type, "frontier variable " + field.name());
            JsonNode baselineTree = toTree(baselineValue, type, "frontier baseline variable " + field.name());
            // Business equals may ignore persisted fields; tree equality may ignore decimal scale.
            if (!Arrays.equals(mapper.writeValueAsBytes(currentTree), mapper.writeValueAsBytes(baselineTree))) {
                encoded.set(field.name(), currentTree);
            }
        }
        return encoded;
    }

    /**
     * Encodes caller-supplied Start values without inventing values for omitted fields.
     *
     * <p>Absence and an explicit {@code null} have different Process semantics: an absent
     * value receives the definition-owned default when the first Machine Turn starts, while
     * an explicit {@code null} overrides that default. Later continuations are always complete.</p>
     */
    private ObjectNode encodeInitialProcessVariables(Map<String, Object> source, String location) {
        return encodeInitialProcessVariables(mapper, limits, schema, variableTypes, source, location);
    }

    private static ObjectNode encodeInitialProcessVariables(ObjectMapper mapper, Limits limits,
            ProcessStateSchema schema, Map<String, JavaType> types, Map<String, ?> source, String location) {
        Map<String, ?> variables = encodingValues(source, location);
        for (String name : variables.keySet()) {
            if (!schema.requireField(name).startInput()) {
                throw invalid("Process variable is not a Start input: " + name, null);
            }
            requireNullableProcessValue(schema, name, variables.get(name));
        }
        ObjectNode encoded = mapper.createObjectNode();
        for (String name : new TreeSet<>(variables.keySet())) {
            encoded.set(name, toTree(mapper, limits, variables.get(name), types.get(name), location + " " + name));
        }
        return encoded;
    }

    /**
     * Converts a called-Process input map according to the called Process's parameter contract.
     */
    public Map<String, Object> normalizeProcessCallInput(ProcessCallPlan processCall, Map<String, Object> source) {
        ProcessCallPlan call = Objects.requireNonNull(processCall, "processCall");
        Map<String, Object> input = schema.validateStartInput(Objects.requireNonNull(source, "source"));
        Set<String> expectedSources = call
            .inputs()
            .stream()
            .filter(binding -> binding.sourceExpression() != null)
            .map(ProcessCallPlan.Input::target)
            .collect(Collectors.toSet());
        if (!input.keySet().equals(expectedSources)) {
            throw invalid("Process call source input does not match the admitted mapping", null);
        }
        Map<String, Object> normalized = new LinkedHashMap<>();
        input.forEach((name, value) -> normalized.put(name, convertProcessCallValue(name, value)));
        call
            .inputs()
            .stream()
            .filter(binding -> binding.value() != null)
            .forEach(binding -> {
                JavaType type = variableTypes.get(binding.target());
                normalized.put(binding.target(), DataTypes.parseInputLiteral(type.getRawClass(), binding.value()));
            });
        return Collections.unmodifiableMap(normalized);
    }

    /**
     * Check erased containers at the call boundary even if the child never reaches a checkpoint.
     * Only the top-level value is eligible for scalar conversion.
     */
    public Object convertProcessCallValue(String target, Object value) {
        JavaType type = Objects.requireNonNull(variableTypes.get(target), "Unknown Process call target");
        Class<?> raw = boxed(type.getRawClass());
        final Object converted;
        try {
            converted = DataTypes.transfer(value, raw);
        } catch (DataTypeException.SourceReadException failure) {
            // The application did not supply a value. Preserve ordinary turn-fault handling.
            throw failure;
        } catch (DataTypeException.ConversionException failure) {
            throw new InvalidProcessCallValueException(
                    "Cannot convert value for '" + target + "' to " + type.toCanonical());
        }
        requireDeclaredValue(converted, type, ignored -> new InvalidProcessCallValueException(
                "Value for '" + target + "' does not match the declared type " + type.toCanonical()));
        return converted;
    }

    public static final class InvalidProcessCallValueException extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        private InvalidProcessCallValueException(String message) {
            super(message);
        }
    }

    private Map<String, Object> decodeProcessVariables(JsonNode source, String location) {
        if (source == null || !source.isObject()) {
            throw invalid(location + " must be an object", null);
        }
        ObjectNode encoded = source.asObject();
        requireExactProperties(encoded, variableTypes.keySet(), location);
        Map<String, Object> variables = new LinkedHashMap<>();
        for (ProcessStateField field : schema.fields()) {
            Object decoded =
                    fromTree(encoded.get(field.name()), variableTypes.get(field.name()), location + " " + field.name());
            if (decoded == null && !field.nullable()) {
                throw invalid("Process variable is not nullable: " + field.name(), null);
            }
            variables.put(field.name(), decoded);
        }
        return variables;
    }

    private Map<String, Object> decodeProcessVariableDelta(JsonNode source, Map<String, Object> baseline) {
        if (source == null || !source.isObject()) {
            throw invalid("Frontier variable delta must be an object", null);
        }
        Map<String, Object> variables = new LinkedHashMap<>(structural(() -> schema.validateCompleteState(baseline)));
        for (Map.Entry<String, JsonNode> property : source.asObject().properties()) {
            String name = property.getKey();
            ProcessStateField field = structural(() -> schema.requireField(name));
            Object decoded = fromTree(property.getValue(), variableTypes.get(name), "frontier variable " + name);
            if (decoded == null && !field.nullable()) {
                throw invalid("Process variable is not nullable: " + name, null);
            }
            variables.put(name, decoded);
        }
        return structural(() -> schema.validateCompleteState(variables));
    }

    private Map<String, Object> frontierBaseline(List<BranchFrame> branches,
            Map<FrontierId, FrontierSnapshot> frontiers) {
        if (branches.isEmpty()) {
            return null;
        }
        BranchFrame top = branches.get(branches.size() - 1);
        if (top instanceof ConcurrentBranchFrame concurrent) {
            return concurrent.fork().baselineVariables();
        }
        if (top instanceof MultiInstanceBranchFrame iteration) {
            return requireIterationController(iteration, frontiers).variables();
        }
        throw invalid("Unsupported frontier branch ancestry", null);
    }

    private FrontierSnapshot requireIterationController(MultiInstanceBranchFrame iteration,
            Map<FrontierId, FrontierSnapshot> frontiers) {
        FrontierSnapshot parent = frontiers.get(iteration.parentFrontierId());
        MultiInstanceState controller = parent == null ? null : parent.multiInstanceController();
        if (controller == null || !controller.loopId().equals(iteration.loopId())
                || !controller.activeIndices().contains(iteration.index())) {
            throw invalid("Parallel iteration does not reference an active controller in this continuation", null);
        }
        return parent;
    }

    private Map<String, Object> decodeInitialProcessVariables(JsonNode source, String location) {
        if (source == null || !source.isObject()) {
            throw invalid(location + " must be an object", null);
        }
        ObjectNode encoded = source.asObject();
        Map<String, Object> variables = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> property : encoded.properties()) {
            String name = property.getKey();
            ProcessStateField field = structural(() -> schema.requireField(name));
            if (!field.startInput()) {
                throw invalid("Process variable is not a Start input: " + name, null);
            }
            Object decoded = fromTree(property.getValue(), variableTypes.get(name), location + " " + name);
            if (decoded == null && !field.nullable()) {
                throw invalid("Process variable is not nullable: " + name, null);
            }
            variables.put(name, decoded);
        }
        return variables;
    }

    private ObjectNode encodeFrame(ScopeFrame frame, FrameDescriptor descriptor, JavaType itemType) {
        ObjectNode encoded = mapper.createObjectNode();
        encoded.put("kind", descriptor.kind().name());
        encoded.put("loopId", descriptor.loopId());
        encoded.put("position", frame.position());
        if (frame instanceof ForEachFrame forEach) {
            if (forEach.snapshotSize() > limits.maxCollectionEntries()) {
                throw new DurableEncodingLimitException("Foreach snapshot exceeds the persistence limit");
            }
            DurableMachinePlan.Iteration.ForEach loop = requireSequentialIteration(descriptor.loopId());
            List<Object> completedResults = forEach.completedResults();
            int expectedResults = loop.outputSourceVariable() == null ? 0 : forEach.position();
            if (completedResults.size() != expectedResults) {
                throw invalid("Foreach completed results do not match its position", null);
            }
            ArrayNode snapshot = encoded.putArray("snapshot");
            for (Object item : forEach.snapshotForEncoding()) {
                snapshot.add(toTree(item, itemType, "foreach item " + descriptor.loopId()));
            }
            if (loop.outputSourceVariable() != null) {
                JavaType resultType = variableTypes.get(loop.outputSourceVariable());
                ArrayNode results = encoded.putArray("results");
                for (Object result : completedResults) {
                    results.add(toTree(result, resultType, "foreach result " + descriptor.loopId()));
                }
            }
        } else if (frame instanceof ParallelForEachFrame parallel) {
            encoded.set("item",
                    toTree(parallel.currentValue(), itemType, "parallel foreach item " + descriptor.loopId()));
        }
        return encoded;
    }

    private ScopeFrame decodeFrame(JsonNode source, FrameDescriptor descriptor, JavaType itemType) {
        if (source == null || !source.isObject()) {
            throw invalid("Scope frame must be an object", null);
        }
        ObjectNode frame = source.asObject();
        Set<String> properties = switch (descriptor.kind()) {
            case FOR_EACH -> requireSequentialIteration(descriptor.loopId()).outputSourceVariable() == null
                    ? Set.of("kind", "loopId", "position", "snapshot")
                    : Set.of("kind", "loopId", "position", "snapshot", "results");
            case PARALLEL_FOR_EACH -> Set.of("kind", "loopId", "position", "item");
            case WHILE -> Set.of("kind", "loopId", "position");
        };
        requireExactProperties(frame, properties, "scope frame");
        if (!descriptor.kind().name().equals(text(frame, "kind")) || !descriptor
            .loopId()
            .equals(text(frame, "loopId"))) {
            throw invalid("Scope frame does not match Process Definition", null);
        }
        int position = integer(frame, "position");
        if (descriptor.kind() == FrameKind.WHILE) {
            if (position < 0 || descriptor.maxIterations() != null && position >= descriptor.maxIterations()) {
                throw invalid("While scope position exceeds the Process Definition bound", null);
            }
            return structural(() -> new WhileFrame(descriptor.loopId(), position));
        }
        if (descriptor.kind() == FrameKind.PARALLEL_FOR_EACH) {
            if (position < 0) {
                throw invalid("Parallel foreach position must be non-negative", null);
            }
            Object item = fromTree(frame.get("item"), itemType, "parallel foreach item " + descriptor.loopId());
            return new ParallelForEachFrame(descriptor.loopId(), position, item);
        }
        DurableMachinePlan.Iteration.ForEach sequential = requireSequentialIteration(descriptor.loopId());
        JsonNode snapshot = frame.get("snapshot");
        if (!snapshot.isArray() || snapshot.size() > limits.maxCollectionEntries()) {
            throw invalid("Foreach snapshot is invalid", null);
        }
        List<Object> items = new ArrayList<>(snapshot.size());
        for (JsonNode item : snapshot) {
            items.add(fromTree(item, itemType, "foreach item " + descriptor.loopId()));
        }
        if (sequential.outputSourceVariable() == null) {
            return new ForEachFrame(descriptor.loopId(), position, items);
        }
        JsonNode results = frame.get("results");
        if (!results.isArray() || results.size() != position || results.size() > limits.maxCollectionEntries()) {
            throw invalid("Foreach completed results do not match its position", null);
        }
        JavaType resultType = variableTypes.get(sequential.outputSourceVariable());
        List<Object> completedResults = new ArrayList<>(results.size());
        for (JsonNode result : results) {
            completedResults.add(fromTree(result, resultType, "foreach result " + descriptor.loopId()));
        }
        return new ForEachFrame(descriptor.loopId(), position, items, completedResults);
    }

    private JsonNode toTree(Object value, JavaType type, String location) {
        return toTree(mapper, limits, value, type, location);
    }

    private static JsonNode toTree(ObjectMapper mapper, Limits limits, Object value, JavaType type, String location) {
        JsonNode tree = applicationTree(mapper, limits, value, type, location);
        // Recovery must preserve canonical bytes, including numeric representation.
        // Keep application getters, container traversal and typed restoration outside
        // the pure JSON budget checks: callbacks can invoke another codec themselves.
        byte[] encoded = writeBounded(mapper, limits, tree, location);
        final Object restored;
        try {
            restored = fromTree(mapper, readTree(mapper, encoded), type, location);
        } catch (Exception failure) {
            throw invalid(location + " is not a supported typed JSON value", failure);
        }
        JsonNode restoredTree = applicationTree(mapper, limits, restored, type, location);
        if (!Arrays.equals(encoded, writeBounded(mapper, limits, restoredTree, location))) {
            throw invalid(location + " changes its canonical JSON representation after typed restoration", null);
        }
        return tree;
    }

    private static JsonNode applicationTree(ObjectMapper mapper, Limits limits, Object value, JavaType type,
            String location) {
        try {
            requireDeclaredValue(value, type, mismatch -> invalid(location + " does not match declared type " + mismatch,
                    null));
        } catch (DurableEncodingLimitException failure) {
            throw invalid(location + " could not be read", failure);
        }
        try {
            JsonNode tree = mapper.valueToTree(value);
            // writeTree may retain containers backed by application Maps, Lists or node factories.
            // Validate each child as it is copied once into our own containers. A separate
            // validation pass followed by deepCopy would trust mutable application contents.
            return copyEncodingTree(mapper, tree, limits.maxDepth(), 0);
        } catch (EncodingTreeDepthException failure) {
            throw new DurableEncodingLimitException(location + " exceeds the JSON depth limit", failure);
        } catch (Exception failure) {
            if (failure instanceof DatabindException && failure.getCause() instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw invalid(location + " is not a supported typed JSON value", failure);
        }
    }

    private static <T> Map<String, T> encodingValues(Map<String, T> values, String location) {
        try {
            Map<String, T> copy = new LinkedHashMap<>();
            for (Map.Entry<String, T> entry : Objects.requireNonNull(values, location).entrySet()) {
                String name = entry.getKey();
                if (copy.containsKey(name)) {
                    throw invalid(location + " contains duplicate field names", null);
                }
                copy.put(name, entry.getValue());
            }
            return copy;
        } catch (DurableEncodingLimitException failure) {
            throw invalid(location + " could not be read", failure);
        }
    }

    private static void requireDeclaredValue(Object value, JavaType type,
            Function<JavaType, IllegalArgumentException> mismatch) {
        if (value == null) {
            return;
        }
        if (!boxed(type.getRawClass()).isInstance(value)) {
            throw mismatch.apply(type);
        }
        // Erased containers must obey the same declared-value rule as a scalar variable.
        // Stop at application objects; their structure is validated by the existing typed read.
        if (type.isMapLikeType()) {
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
                requireDeclaredValue(entry.getKey(), type.getKeyType(), mismatch);
                requireDeclaredValue(entry.getValue(), type.getContentType(), mismatch);
            }
        } else if (type.isCollectionLikeType()) {
            for (Object item : (Collection<?>) value) {
                requireDeclaredValue(item, type.getContentType(), mismatch);
            }
        } else if (type.isArrayType() && !type.getContentType().isPrimitive()) {
            for (int index = 0; index < Array.getLength(value); index++) {
                requireDeclaredValue(Array.get(value, index), type.getContentType(), mismatch);
            }
        }
    }

    private Object fromTree(JsonNode value, JavaType type, String location) {
        return fromTree(mapper, value, type, location);
    }

    private static Object fromTree(ObjectMapper mapper, JsonNode value, JavaType type, String location) {
        String message = location + " does not match declared type " + type;
        JsonParser parser = mapper.treeAsTokens(value);
        try (parser) {
            return mapper.readerFor(type).with(JsonNodeFactory.instance).readValue(parser);
        } catch (MismatchedInputException | InputCoercionException failure) {
            // Only this retained value's input failure is structural. Application callbacks
            // may perform their own JSON reads and propagate the same exception types.
            if (failure.processor() == parser) {
                throw new InvalidDurableStateException(message, failure);
            }
            throw invalid(message, failure);
        } catch (Exception failure) {
            if (failure instanceof DatabindException && failure.getCause() instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw invalid(message, failure);
        }
    }

    private Map<String, JavaType> resolveVariableTypes(TypeFactory types) {
        Map<String, JavaType> resolved = new LinkedHashMap<>();
        for (ProcessStateField field : schema.fields()) {
            resolved.put(field.name(), requirePortableType(mapper, resolveDeclaredType(types, field.declaredType())));
        }
        return Collections.unmodifiableMap(resolved);
    }

    private void validateParallelLoopTypes(TypeFactory types) {
        for (Map.Entry<String, DurableMachinePlan.Iteration.ForEach> entry : parallelIterations.entrySet()) {
            String iterationId = entry.getKey();
            DurableMachinePlan.Iteration.ForEach loop = entry.getValue();
            JavaType inputCollection = loopCollectionTypes.get(iterationId);
            JavaType outputTarget =
                    loop.outputTargetVariable() == null ? null : variableTypes.get(loop.outputTargetVariable());
            JavaType outputSource =
                    loop.outputSourceVariable() == null ? null : variableTypes.get(loop.outputSourceVariable());
            JavaType declaredItem = resolveDeclaredType(types, loop.itemType());
            JavaType iterationItem = loopElementTypes.get(iterationId);
            boolean compatibleItemType = compatibleElementType(declaredItem, iterationItem);
            if (inputCollection == null || inputCollection.getContentType() == null
                    || !List.class.isAssignableFrom(inputCollection.getRawClass()) || iterationItem == null
                    || !compatibleItemType) {
                throw invalid("Parallel foreach input List item type must equal itemType: " + iterationId, null);
            }
            if (loop.outputTargetVariable() != null
                    && (outputTarget == null || outputTarget.getContentType() == null || outputSource == null
                    || !outputTarget.getContentType().equals(outputSource))) {
                throw invalid("Parallel foreach output target item type must equal output source type: " + iterationId,
                        null);
            }
        }
    }

    private static boolean compatibleElementType(JavaType declared, JavaType resolved) {
        return resolved != null
                && (declared.getRawClass() == Object.class
                || declared.getRawClass().equals(resolved.getRawClass())
                && (!declared.hasGenericTypes() || declared.equals(resolved)));
    }

    private Map<String, List<JavaType>> resolveFrameTypes(TypeFactory types) {
        Map<String, List<JavaType>> resolved = new LinkedHashMap<>();
        for (ResumeDescriptor resume : resumes.values()) {
            List<JavaType> fields = new ArrayList<>();
            for (FrameDescriptor frame : resume.expectedFramePath()) {
                JavaType inferred = loopElementTypes.get(frame.loopId());
                fields.add(
                        frame.kind() != FrameKind.WHILE
                        ? inferred != null
                        ? inferred
                        : requirePortableType(mapper, resolveDeclaredType(types, frame.itemType()))
                        : null);
            }
            resolved.put(resume.resumePoint().key(), Collections.unmodifiableList(fields));
        }
        return Collections.unmodifiableMap(resolved);
    }

    private LoopTypes resolveLoopTypes(TypeFactory types) {
        Map<String, JavaType> collections = new LinkedHashMap<>();
        Map<String, JavaType> elements = new LinkedHashMap<>();
        for (Map.Entry<String, DurableMachinePlan.Iteration> iteration : iterations.entrySet()) {
            if (!(iteration.getValue() instanceof DurableMachinePlan.Iteration.ForEach loop)) {
                continue;
            }
            String iterationId = iteration.getKey();
            Map<String, JavaType> visible = new LinkedHashMap<>(variableTypes);
            ResumeDescriptor entry = resumes.get(ResumePoint.beforeElement(iterationId).key());
            if (entry != null) {
                for (FrameDescriptor frame : entry.expectedFramePath()) {
                    DurableMachinePlan.Iteration ancestorIteration = iterations.get(frame.loopId());
                    if (!(ancestorIteration instanceof DurableMachinePlan.Iteration.ForEach ancestor)) {
                        continue;
                    }
                    JavaType ancestorElement = resolveLoopElementType(ancestor, visible, types);
                    visible.put(ancestor.itemVariable(), ancestorElement);
                    if (ancestor.indexVariable() != null) {
                        visible.put(ancestor.indexVariable(), types.constructType(Integer.class));
                    }
                }
            }
            JavaType collection = visible.get(loop.collectionVariable());
            collections.put(iterationId, collection);
            elements.put(iterationId, resolveLoopElementType(loop, visible, types));
        }
        return new LoopTypes(Collections.unmodifiableMap(collections), Collections.unmodifiableMap(elements));
    }

    private JavaType resolveLoopElementType(DurableMachinePlan.Iteration.ForEach loop, Map<String, JavaType> visible,
            TypeFactory types) {
        JavaType declared = resolveDeclaredType(types, loop.itemType());
        JavaType collection = visible.get(loop.collectionVariable());
        if (collection == null || collection.getContentType() == null) {
            return requirePortableType(mapper, declared);
        }
        JavaType inferred = collection.getContentType();
        return inferred.getRawClass() == Object.class && declared.getRawClass() != Object.class
                ? requirePortableType(mapper, declared)
                : requirePortableType(mapper, inferred);
    }

    private record LoopTypes(Map<String, JavaType> collections, Map<String, JavaType> elements) {}

    private Map<String, Map<String, JavaType>> resolveActionInputTypes(TypeFactory types) {
        Map<String, Map<String, JavaType>> resolved = new LinkedHashMap<>();
        for (Map.Entry<String, ActionPlan> entry : actions.entrySet()) {
            ActionPlan action = entry.getValue();
            LinkedHashMap<String, JavaType> fields = new LinkedHashMap<>();
            for (ActionPlan.Input input : action.inputs()) {
                if (!effectMetaInput(input)) {
                    fields.put(input.target(),
                            requirePortableType(mapper, resolveDeclaredType(types, input.declaredType())));
                }
            }
            resolved.put(entry.getKey(), Collections.unmodifiableMap(fields));
        }
        return Collections.unmodifiableMap(resolved);
    }

    private ActionPlan requireEffectAction(String elementId) {
        ActionPlan action = actions.get(elementId);
        if (action == null || action.execution() != ActionExecution.EFFECT) {
            throw invalid("Effect Action is absent from the exact Process Definition: " + elementId, null);
        }
        return action;
    }

    private static boolean effectMetaInput(ActionPlan.Input input) {
        return input.source() instanceof ActionPlan.InputSource.EffectId;
    }

    private void requireNullableProcessValue(String name, Object value) {
        requireNullableProcessValue(schema, name, value);
    }

    private static void requireNullableProcessValue(ProcessStateSchema schema, String name, Object value) {
        ProcessStateField field = schema.requireField(name);
        if (value == null && !field.nullable()) {
            throw invalid("Process variable is not nullable: " + name, null);
        }
    }

    private Map<String, Object> decodeTypedObject(byte[] source, Map<String, JavaType> contract, String location) {
        byte[] bytes = Objects.requireNonNull(source, "source").clone();
        if (bytes.length == 0 || bytes.length > limits.maxBytes()) {
            throw invalid(location + " byte length is invalid", null);
        }
        try {
            JsonNode parsed = readTree(bytes);
            if (parsed == null || !parsed.isObject()) {
                throw invalid(location + " root must be an object", null);
            }
            ObjectNode root = parsed.asObject();
            requireExactProperties(root, contract.keySet(), location);
            rejectUnsafeTree(root);
            LinkedHashMap<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<String, JavaType> field : contract.entrySet()) {
                result.put(field.getKey(),
                        fromTree(root.get(field.getKey()), field.getValue(), location + ' ' + field.getKey()));
            }
            return Collections.unmodifiableMap(result);
        } catch (RuntimeException failure) {
            if (failure instanceof IllegalArgumentException illegal) {
                throw illegal;
            }
            throw invalid(location + " decoding failed", failure);
        } catch (Exception failure) {
            throw invalid(location + " decoding failed", failure);
        }
    }

    private JsonNode readTree(byte[] source) {
        return readTree(mapper, source);
    }

    private static JsonNode readTree(ObjectMapper mapper, byte[] source) {
        try {
            return parseTree(mapper, source);
        } catch (RuntimeException malformed) {
            throw new InvalidDurableStateException("Durable JSON structure is invalid", malformed);
        }
    }

    private static JsonNode parseTree(ObjectMapper mapper, byte[] source) {
        try (JsonParser parser = new JsonParserDelegate(mapper.createParser(source)) {
            @Override
            public NumberTypeFP getNumberTypeFP() {
                // Float and Double both encode negative zero as -0.0; BigDecimal loses its sign.
                // Preserve that exact representation and keep every other decimal's precision and scale.
                return "-0.0".equals(delegate.getString()) ? NumberTypeFP.DOUBLE64 : NumberTypeFP.BIG_DECIMAL;
            }
        }) {
            return mapper.readTree(parser);
        }
    }

    private byte[] writeBounded(JsonNode value, String location) {
        return writeBounded(mapper, limits, value, location);
    }

    private static byte[] writeBounded(ObjectMapper mapper, Limits limits, JsonNode value, String location) {
        try {
            rejectUnsafeTree(value);
            byte[] encoded = mapper.writeValueAsBytes(value);
            if (encoded.length > limits.maxBytes()) {
                throw new DurableEncodingLimitException(location + " exceeds the byte limit");
            }
            // A committed value must also satisfy recovery's token, string, name and number limits.
            // Tree conversion alone bypasses the constraints enforced by the byte-stream parser.
            parseTree(mapper, encoded);
            return encoded;
        } catch (StreamConstraintsException failure) {
            throw new DurableEncodingLimitException(location + " exceeds the JSON encoding limits", failure);
        } catch (RuntimeException failure) {
            if (failure instanceof IllegalArgumentException illegal) {
                throw illegal;
            }
            throw invalid(location + " encoding failed", failure);
        } catch (Exception failure) {
            throw invalid(location + " encoding failed", failure);
        }
    }

    private JavaType resolveDeclaredType(TypeFactory types, String declaration) {
        return resolveDeclaredType(types, declaration, classLoader);
    }

    private static JavaType resolveDeclaredType(TypeFactory types, String declaration, ClassLoader classLoader) {
        Class<?> raw = DataTypes.getJavaClass(declaration, classLoader);
        int dimensions = 0;
        while (raw.isArray()) {
            dimensions++;
            raw = raw.getComponentType();
        }
        JavaType[] arguments = DataTypes
            .getTypeArguments(declaration)
            .stream()
            .map(argument -> resolveDeclaredType(types, argument, classLoader))
            .toArray(JavaType[]::new);
        JavaType resolved =
                arguments.length == 0 ? types.constructType(raw) : types.constructParametricType(raw, arguments);
        for (int dimension = 0; dimension < dimensions; dimension++) {
            resolved = types.constructArrayType(resolved);
        }
        return resolved;
    }

    private static void requireStringMapKey(JavaType keyType) {
        if (keyType == null || keyType.getRawClass() != String.class) {
            throw new IllegalArgumentException("Durable Map types require String keys");
        }
    }

    private static JavaType requirePortableType(ObjectMapper mapper, JavaType type) {
        try (JsonParser parser = mapper.createParser("")) {
            requirePortableType(type);
            // Resolve nested declarations before omitted Start values can become a Run.
            // The mapper owns this context; no token or application value is read.
            DeserializationContext context = (DeserializationContext) parser.objectReadContext();
            if (context.findRootValueDeserializer(type) == null) {
                throw new IllegalArgumentException("No JSON reader is available for " + type);
            }
            return type;
        } catch (RuntimeException failure) {
            throw new IllegalArgumentException("Unsupported Durable value declaration: " + type + ": "
                    + failure.getMessage(), failure);
        }
    }

    private static JavaType requirePortableType(JavaType type) {
        if (type == null || type.isJavaLangObject()) {
            throw invalid("Object is not a Durable Process variable type", null);
        }
        Class<?> raw = type.getRawClass();
        if (raw.isPrimitive()) {
            return type;
        }
        if (type.isMapLikeType()) {
            requireStringMapKey(type.getKeyType());
            if (type.getContentType() == null || type.getContentType().isJavaLangObject()) {
                throw invalid("Durable Map types require a concrete value type", null);
            }
            requirePortableType(type.getContentType());
            return type;
        }
        if (type.isCollectionLikeType()) {
            if (!List.class.isAssignableFrom(raw) && raw != Collection.class) {
                throw invalid("Durable collections must use ordered List/Collection semantics", null);
            }
            if (type.getContentType() == null || type.getContentType().isJavaLangObject()) {
                throw invalid("Durable collections require a concrete element type", null);
            }
            requirePortableType(type.getContentType());
            return type;
        }
        if (type.isArrayType()) {
            requirePortableType(type.getContentType());
            return type;
        }
        if ((type.isAbstract() || type.isInterface()) && raw != Map.class && raw != List.class
                && raw != Collection.class) {
            throw invalid("Abstract or polymorphic Durable types are not supported: " + type, null);
        }
        if (raw.getTypeParameters().length > 0 && !type.hasGenericTypes()) {
            throw invalid("Raw generic Durable types are not supported: " + type, null);
        }
        if (raw.isAnonymousClass() || raw.isLocalClass() || Modifier.isAbstract(raw.getModifiers())) {
            throw invalid("Durable type must have stable concrete structure: " + type, null);
        }
        return type;
    }

    boolean isProcessCallCheckpoint(ResumePoint point) {
        return point.isAfterElement() && requireResume(point).boundaryKind() == BoundaryKind.PROCESS_CALL;
    }

    private ResumeDescriptor requireResume(ResumePoint point) {
        if (point.isStart()) {
            return null;
        }
        ResumeDescriptor descriptor = resumes.get(point.key());
        if (descriptor == null) {
            throw invalid("ResumePoint is not present in the exact Process Definition", null);
        }
        return descriptor;
    }

    private void requireFrames(List<ScopeFrame> frames, ResumeDescriptor resume) {
        int expected = resume == null ? 0 : resume.expectedFramePath().size();
        if (frames.size() != expected) {
            throw invalid("Scope-frame depth does not match ResumePoint", null);
        }
        for (int index = 0; index < expected; index++) {
            ScopeFrame frame = Objects.requireNonNull(frames.get(index), "scope frame");
            FrameDescriptor descriptor = resume.expectedFramePath().get(index);
            if (!descriptor.loopId().equals(frame.loopId())
                    || descriptor.kind() == FrameKind.FOR_EACH && !(frame instanceof ForEachFrame)
                    || descriptor.kind() == FrameKind.PARALLEL_FOR_EACH && !(frame instanceof ParallelForEachFrame)
                    || descriptor.kind() == FrameKind.WHILE && !(frame instanceof WhileFrame)) {
                throw invalid("Scope frame does not match Process Definition", null);
            }
            if (frame instanceof WhileFrame whileFrame && descriptor.maxIterations() != null
                    && whileFrame.position() >= descriptor.maxIterations()) {
                throw invalid("While scope position exceeds the Process Definition bound", null);
            }
        }
    }

    private static void requireStandardNode(JsonNode node) {
        if (node == null) {
            throw invalid("JSON tree must not be null", null);
        }
        // A tree must retain the same meaning when written. Exact classes exclude
        // application nodes that report one value but serialize another. Jackson 3
        // represents ordinary byte[] values as embedded POJONode values.
        if (!STANDARD_NODE_TYPES.contains(node.getClass())
                && !(node.getClass() == POJONode.class && ((POJONode) node).getPojo() instanceof byte[])) {
            throw invalid("Non-standard JSON nodes are not supported", null);
        }
        if (node.getClass() == DecimalNode.class
                && (node.decimalValue() == null || node.decimalValue().getClass() != BigDecimal.class)) {
            throw invalid("Non-standard decimal values are not supported", null);
        }
        if (node.getClass() == BigIntegerNode.class
                && (node.bigIntegerValue() == null || node.bigIntegerValue().getClass() != BigInteger.class)) {
            throw invalid("Non-standard integer values are not supported", null);
        }
        if (node.isFloatingPointNumber() && !node.isBigDecimal() && !Double.isFinite(node.doubleValue())) {
            throw invalid("Non-finite numbers are not supported", null);
        }
    }

    private static JsonNode copyEncodingTree(ObjectMapper mapper, JsonNode node, int maxDepth, int depth) {
        if (depth > maxDepth) {
            throw new EncodingTreeDepthException();
        }
        requireStandardNode(node);
        if (node.isObject()) {
            ObjectNode copy = mapper.createObjectNode();
            for (Map.Entry<String, JsonNode> property : node.properties()) {
                String name = property.getKey();
                if (DurableJsonFields.isTypeIdentifier(name)) {
                    throw invalid("Persisted type identifiers are not supported", null);
                }
                copy.set(name, copyEncodingTree(mapper, property.getValue(), maxDepth, depth + 1));
            }
            return copy;
        }
        if (node.isArray()) {
            ArrayNode copy = mapper.createArrayNode();
            for (JsonNode child : node) {
                copy.add(copyEncodingTree(mapper, child, maxDepth, depth + 1));
            }
            return copy;
        }
        // Jackson binary leaves can retain application-owned byte arrays.
        if (node.getClass() == BinaryNode.class || node.getClass() == POJONode.class) {
            return mapper.getNodeFactory().binaryNode(node.binaryValue().clone());
        }
        return node;
    }

    private static final class EncodingTreeDepthException extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
    }

    private static void rejectUnsafeTree(JsonNode node) {
        requireStandardNode(node);
        if (node.isObject()) {
            for (Map.Entry<String, JsonNode> property : node.properties()) {
                if (DurableJsonFields.isTypeIdentifier(property.getKey())) {
                    throw invalid("Persisted type identifiers are not supported", null);
                }
                rejectUnsafeTree(property.getValue());
            }
        } else if (node.isArray()) {
            for (JsonNode child : node) {
                rejectUnsafeTree(child);
            }
        }
    }

    private static void requireExactProperties(ObjectNode node, Set<String> expected, String location) {
        if (node.size() != expected.size() || !new HashSet<>(node.propertyNames()).equals(expected)) {
            throw invalid(location + " properties do not match the fixed contract", null);
        }
    }

    private static String text(ObjectNode node, String name) {
        JsonNode value = node.get(name);
        if (value == null || !value.isString() || value.stringValue().isBlank()) {
            throw invalid(name + " must be non-blank text", null);
        }
        return value.stringValue();
    }

    private static int integer(ObjectNode node, String name) {
        JsonNode value = node.get(name);
        if (value == null || !value.isInt()) {
            throw invalid(name + " must be a 32-bit integer", null);
        }
        return value.intValue();
    }

    private static Class<?> boxed(Class<?> type) {
        if (!type.isPrimitive()) {
            return type;
        }
        if (type == int.class) {
            return Integer.class;
        }
        if (type == long.class) {
            return Long.class;
        }
        if (type == boolean.class) {
            return Boolean.class;
        }
        if (type == double.class) {
            return Double.class;
        }
        if (type == float.class) {
            return Float.class;
        }
        if (type == short.class) {
            return Short.class;
        }
        if (type == byte.class) {
            return Byte.class;
        }
        if (type == char.class) {
            return Character.class;
        }
        return type;
    }

    private static ClassLoader contextClassLoader() {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        return loader == null ? DurableValueSerializer.class.getClassLoader() : loader;
    }

    /**
     * Resolves a declared Durable type with this definition's class loader.
     *
     * <p>This is used by the paired runtime program when mapping typed Process-call I/O.</p>
     */
    public Class<?> resolveJavaClass(String dataType) {
        return DataTypes.getJavaClass(dataType, classLoader);
    }

    // Validate only kernel-owned coordinates and container invariants here. Application value
    // restoration (fromTree) must finish before entering this boundary.
    private static <T> T structural(Supplier<T> validation) {
        try {
            return validation.get();
        } catch (InvalidDurableStateException invalid) {
            throw invalid;
        } catch (IllegalArgumentException invalid) {
            throw new InvalidDurableStateException(invalid.getMessage(), invalid);
        }
    }

    private static IllegalArgumentException invalid(String message, Throwable cause) {
        // Explicit fixed-contract validation is distinct from a failure in application value construction.
        return cause == null ? new InvalidDurableStateException(message) : new IllegalArgumentException(message, cause);
    }

    public record Limits(int maxBytes, int maxDepth, long maxTokens, int maxCollectionEntries, int maxStringBytes,
            int maxNameBytes, int maxNumberCharacters) {
        public Limits {
            if (maxBytes <= 0 || maxBytes > ABSOLUTE_MAX_BYTES) {
                throw new IllegalArgumentException("maxBytes must be in (0, 4 MiB]");
            }
            if (maxDepth <= 0 || maxTokens <= 0 || maxCollectionEntries <= 0 || maxStringBytes <= 0 || maxNameBytes <= 0
                    || maxNumberCharacters <= 0) {
                throw new IllegalArgumentException("Snapshot limits must be positive");
            }
        }

        public static Limits defaults() {
            // The UTF-8 parser counts bytes, while declared names are bounded in Unicode code points.
            int maxNameBytes = 4 * Math.max(ProcessStateField.MAX_NAME_CHARACTERS, DurablePayload.MAX_KEY_CHARACTERS);
            int maxBytes = DurablePayload.defaultMaxEncodedBytes();
            return new Limits(maxBytes, 64, 200_000, 100_000, maxBytes, maxNameBytes, 1_000);
        }
    }
}
