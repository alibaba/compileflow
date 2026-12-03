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
package com.alibaba.compileflow.engine.core.mapping;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ProcessDataMapper;
import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.fasterxml.jackson.annotation.JsonValue;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.time.LocalDate;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.xml.namespace.QName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleModule;

class JacksonProcessDataMapperTest {
    private final JacksonProcessDataMapper mapper = JacksonProcessDataMapper.createDefault();

    @Test
    void mapsObjectsThroughTheCanonicalVariablesMap() {
        Map<String, Object> variables = mapper.toVariables(new Input("created", 3));
        Output output = mapper.fromVariables(variables, Output.class);

        assertThat(variables).containsEntry("state", "created").containsEntry("count", 3);
        assertThat(output.state).isEqualTo("created");
        assertThat(output.count).isEqualTo(3);
    }

    @Test
    void reconstructsTypedOutputFromReadOnlyMapsWithSpecificValueTypes() {
        ProcessDataMapper contract = mapper;
        Map<String, Integer> counts = Map.of("count", 3);
        Map<String, String> states = Map.of("state", "created");

        assertThat(contract.fromVariables(counts, Output.class).count).isEqualTo(3);
        assertThat(mapper.fromVariables(states, Output.class).state).isEqualTo("created");
        Map<?, ?> identity = contract.fromVariables(counts, Map.class);
        assertThat(identity).isSameAs(counts);
        assertThat(counts).containsExactlyEntriesOf(Map.of("count", 3));
        assertThat(states).containsExactlyEntriesOf(Map.of("state", "created"));
    }

    @Test
    void snapshotsMapsAndRejectsNonStringKeys() {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("state", "created");

        Map<String, Object> variables = mapper.toVariables(source);
        source.put("state", "changed");

        assertThat(variables).containsEntry("state", "created");
        assertThatThrownBy(() -> mapper.toVariables(Map.of(1, "invalid")))
            .isInstanceOf(CompileFlowException.ValidationException.class)
            .hasMessageContaining("keys must be strings");
    }

    @Test
    void rejectsDuplicateStringKeysEvenWhenTheFirstValueIsNull() {
        for (Object value : new Object[] {null, "private-value"}) {
            Map<String, Object> source = new IdentityHashMap<>();
            source.put(new String("private-variable"), value);
            source.put(new String("private-variable"), value);
            assertThat(source).hasSize(2);

            assertThatThrownBy(() -> mapper.toVariables(source))
                .isInstanceOf(CompileFlowException.ValidationException.class)
                .hasMessageContaining("duplicate string keys")
                .hasMessageNotContaining("private-variable")
                .hasMessageNotContaining("private-value");
        }
    }

    @Test
    void bindsJacksonReadablePropertiesAndKeepsExplicitNulls() {
        JacksonProcessDataMapper configured = new JacksonProcessDataMapper(JsonMapper
            .builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .build());
        NamedInput input = new NamedInput("Ada", "C-42", "ignored", "write-only", "read-only", "class-ignored", null);

        Map<String, Object> variables = configured.toVariables(input);

        assertThat(variables).containsOnlyKeys("display_name", "customer_id", "read_only", "nullable");
        assertThat(variables)
            .containsEntry("display_name", "Ada")
            .containsEntry("customer_id", "C-42")
            .containsEntry("read_only", "read-only")
            .containsEntry("nullable", null);
        NamedOutput output = configured.fromVariables(variables, NamedOutput.class);
        assertThat(output).isEqualTo(new NamedOutput("Ada", "C-42", "read-only", null));
    }

    @Test
    void usesJacksonFieldVisibilityWithoutReadingHiddenGetters() {
        assertThat(mapper.toVariables(new FieldInput())).containsExactlyEntriesOf(Map.of("value", "field"));
    }

    @Test
    void doesNotRunJsonSerializersToReadInputMembers() {
        AtomicInteger serializations = new AtomicInteger();
        SimpleModule module = new SimpleModule();
        module.addSerializer(Payload.class, new ValueSerializer<Payload>() {
            @Override
            public void serialize(Payload value, JsonGenerator generator, SerializationContext context) {
                serializations.incrementAndGet();
                generator.writeString("json-form");
            }
        });
        JacksonProcessDataMapper configured =
                new JacksonProcessDataMapper(JsonMapper.builder().addModule(module).build());

        Map<String, Object> variables = configured.toVariables(new PayloadInput(new Payload("member")));

        assertThat(variables.get("payload")).isEqualTo(new Payload("member"));
        assertThat(serializations).hasValue(0);
        // Output reconstruction deliberately retains the configured Jackson conversion policy.
        assertThat(configured.fromVariables(variables, JsonOutput.class).payload()).isEqualTo("json-form");
        assertThat(serializations).hasValue(1);
    }

    @Test
    void rejectsAnnotationsThatReplaceOrExpandTopLevelVariables() {
        for (Object input : List.of(new ValueInput(), new AnyInput(), new UnwrappedInput(new Payload("value")))) {
            assertThatThrownBy(() -> mapper.toVariables(input))
                .isInstanceOf(CompileFlowException.ValidationException.class)
                .hasMessageContaining("Failed to map application input");
        }
    }

    @Test
    void ignoresExcludedUnwrappedPropertiesBeforeCheckingInputShape() {
        assertThat(mapper.toVariables(new IgnoredUnwrappedInput())).containsExactlyEntriesOf(Map.of("value", "included"));
    }

    @Test
    void rejectsScalarAndContainerRootsInsteadOfIntrospectingTheirProperties() {
        for (Object input :
                List.of("text", 1, 1.5d, true, LocalDate.of(2026, 1, 1), State.CREATED, new byte[] {1},
                        new String[] {"item"}, List.of("item"), Optional.of("item"))) {
            assertThatThrownBy(() -> mapper.toVariables(input))
                .isInstanceOf(CompileFlowException.ValidationException.class)
                .hasMessageContaining("Failed to map application input");
        }
    }

    @Test
    void rejectsPlatformValueRootsButRetainsThemAsMembers() {
        QName value = new QName("urn:test", "item", "p");

        assertThatThrownBy(() -> mapper.toVariables(value))
            .isInstanceOf(CompileFlowException.ValidationException.class)
            .hasMessageContaining("Failed to map application input");
        assertThat(mapper.toVariables(new QNameInput(value)).get("value")).isSameAs(value);
    }

    @Test
    void bindsApplicationPropertiesFromDynamicProxies() {
        InvocationHandler handler =
                (proxy, method, args) -> {
            if (method.getName().equals("getState")) {
                return "created";
            }
            throw new AssertionError("Unexpected proxy invocation: " + method.getName());
        };
        InputView input = (InputView) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {InputView.class}, handler);

        assertThat(mapper.toVariables(input)).containsExactlyEntriesOf(Map.of("state", "created"));
    }

    @Test
    void propagatesGetterErrorsWithoutWrapping() {
        for (Error fatal : List.of(new AssertionError("fatal getter"), new LinkageError("linkage getter"))) {
            assertThatThrownBy(() -> mapper.toVariables(new FatalInput(fatal))).isSameAs(fatal);
        }
    }

    @Test
    void reportsGetterFailureAsInputMappingFailure() {
        assertThatThrownBy(() -> mapper.toVariables(new BrokenInput()))
            .isInstanceOf(CompileFlowException.ValidationException.class)
            .hasMessageContaining("Failed to map application input")
            .hasMessageNotContaining("private getter value")
            .hasRootCauseInstanceOf(IllegalStateException.class);
    }

    @Test
    void preservesInterruptionFromAnInputGetter() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicBoolean interrupted = new AtomicBoolean();
        Thread caller = new Thread(() -> {
            try {
                mapper.toVariables(new InterruptibleInput(entered, release));
            } catch (Throwable thrown) {
                failure.set(thrown);
                interrupted.set(Thread.currentThread().isInterrupted());
            }
        }, "interrupted-input-mapping-caller");
        caller.start();
        try {
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            caller.interrupt();
            caller.join(5_000);

            assertThat(caller.isAlive()).isFalse();
            assertThat(failure.get())
                .isInstanceOf(CompileFlowException.ValidationException.class)
                .hasRootCauseInstanceOf(InterruptedException.class);
            assertThat(interrupted.get()).isTrue();
        } finally {
            release.countDown();
            caller.interrupt();
            caller.join(5_000);
        }
    }

    @Test
    void doesNotManufactureInterruptionFromABusinessFailureCause() {
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
        try {
            assertThatThrownBy(() -> mapper.toVariables(new HistoricalInterruptionInput()))
                .isInstanceOf(CompileFlowException.ValidationException.class)
                .hasRootCauseInstanceOf(InterruptedException.class);
            assertThat(Thread.currentThread().isInterrupted()).isFalse();
        } finally {
            Thread.interrupted();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"setter", "creator", "getter"})
    void preservesInterruptionDuringOutputConversion(String boundary) throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicBoolean interrupted = new AtomicBoolean();
        Thread caller = new Thread(() -> {
            OUTPUT_CONVERSION.set(() -> {
                entered.countDown();
                release.await();
            });
            try {
                convertOutput(boundary);
            } catch (Throwable thrown) {
                failure.set(thrown);
                interrupted.set(Thread.currentThread().isInterrupted());
            } finally {
                OUTPUT_CONVERSION.remove();
            }
        }, "interrupted-output-mapping-caller");
        caller.start();
        try {
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            caller.interrupt();
            caller.join(5_000);

            assertThat(caller.isAlive()).isFalse();
            assertThat(failure.get()).isInstanceOf(DatabindException.class).hasCauseInstanceOf(
                    InterruptedException.class);
            assertThat(interrupted.get()).isTrue();
        } finally {
            release.countDown();
            caller.interrupt();
            caller.join(5_000);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"setter", "creator", "getter"})
    void doesNotManufactureInterruptionFromOutputConversionBusinessCauses(String boundary) {
        IllegalStateException businessFailure =
                new IllegalStateException("Business failure", new InterruptedException("Historical interruption"));
        OUTPUT_CONVERSION.set(() -> {
            throw businessFailure;
        });
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
        try {
            assertThatThrownBy(() -> convertOutput(boundary)).isInstanceOf(DatabindException.class).hasCause(
                    businessFailure);
            assertThat(Thread.currentThread().isInterrupted()).isFalse();
        } finally {
            OUTPUT_CONVERSION.remove();
            Thread.interrupted();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"setter", "creator", "getter"})
    void preservesOutputConversionErrors(String boundary) {
        AssertionError fatal = new AssertionError("fatal conversion");
        OUTPUT_CONVERSION.set(() -> {
            throw fatal;
        });
        try {
            assertThatThrownBy(() -> convertOutput(boundary)).isSameAs(fatal);
        } finally {
            OUTPUT_CONVERSION.remove();
        }
    }

    private void convertOutput(String boundary) {
        switch (boundary) {
            case "setter" -> mapper.fromVariables(Map.of("value", "input"), CallbackOutputSetter.class);
            case "creator" -> mapper.fromVariables(Map.of("value", "input"), CallbackOutputCreator.class);
            case "getter" -> mapper.fromVariables(Map.of("payload", new CallbackOutputValue()), JsonOutput.class);
            default -> throw new AssertionError("Unknown conversion boundary: " + boundary);
        }
    }

    private static final ThreadLocal<ConversionCallback> OUTPUT_CONVERSION = new ThreadLocal<>();

    @FunctionalInterface
    private interface ConversionCallback {
        void run() throws InterruptedException;
    }

    public static final class CallbackOutputSetter {
        public void setValue(String value) throws InterruptedException {
            OUTPUT_CONVERSION.get().run();
        }
    }

    public static final class CallbackOutputCreator {
        @JsonCreator
        public CallbackOutputCreator(@JsonProperty("value") String value) throws InterruptedException {
            OUTPUT_CONVERSION.get().run();
        }
    }

    public static final class CallbackOutputValue {
        public String getValue() throws InterruptedException {
            OUTPUT_CONVERSION.get().run();
            return "converted";
        }
    }

    public interface InputView {
        String getState();
    }

    private record Input(String state, int count) {}

    private static final class Output {
        public String state;
        public int count;
    }

    @JsonIgnoreProperties("class_ignored")
    private record NamedInput(String displayName, @JsonProperty("customer_id") String customerId,
            @JsonIgnore String ignored, @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String writeOnly,
            @JsonProperty(access = JsonProperty.Access.READ_ONLY) String readOnly, String classIgnored,
            @JsonInclude(JsonInclude.Include.NON_NULL) String nullable) {}

    private record NamedOutput(String displayName, @JsonProperty("customer_id") String customerId, String readOnly,
            String nullable) {}

    @JsonAutoDetect(fieldVisibility = JsonAutoDetect.Visibility.ANY, getterVisibility = JsonAutoDetect.Visibility.NONE)
    private static final class FieldInput {
        private String value = "field";

        public String getHidden() {
            throw new AssertionError("Hidden getter must not be read");
        }
    }

    private record Payload(String value) {}

    private record PayloadInput(Payload payload) {}

    private record JsonOutput(String payload) {}

    private static final class ValueInput {
        @JsonValue
        public Map<String, Object> value() {
            return Map.of("value", "expanded");
        }
    }

    private static final class AnyInput {
        @JsonAnyGetter
        public Map<String, Object> values() {
            return Map.of("value", "expanded");
        }
    }

    private record UnwrappedInput(@JsonUnwrapped Payload payload) {}

    @JsonIgnoreProperties("extra")
    private static final class IgnoredUnwrappedInput {
        public String getValue() {
            return "included";
        }

        @JsonUnwrapped
        public Payload getExtra() {
            throw new AssertionError("Class-ignored getter must not be read");
        }
    }

    private enum State {
        CREATED
    }

    private record QNameInput(QName value) {}

    private static final class FatalInput {
        private final Error failure;

        private FatalInput(Error failure) {
            this.failure = failure;
        }

        public String getValue() {
            throw failure;
        }
    }

    private static final class InterruptibleInput {
        private final CountDownLatch entered;
        private final CountDownLatch release;

        private InterruptibleInput(CountDownLatch entered, CountDownLatch release) {
            this.entered = entered;
            this.release = release;
        }

        public String getValue() throws InterruptedException {
            entered.countDown();
            release.await();
            return "released";
        }
    }

    private static final class HistoricalInterruptionInput {
        public String getValue() {
            throw new IllegalStateException("Business failure with a historical cause",
                    new InterruptedException("Historical interruption"));
        }
    }

    private static final class BrokenInput {
        public String getValue() {
            throw new IllegalStateException("private getter value");
        }
    }
}
