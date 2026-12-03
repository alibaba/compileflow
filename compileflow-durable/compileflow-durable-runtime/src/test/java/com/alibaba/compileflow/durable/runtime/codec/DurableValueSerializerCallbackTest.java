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

import static com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializerTest.bytes;
import static com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializerTest.serializerForResultValue;
import static com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializerTest.serializerForValue;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.InvalidDurableStateException;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DurableValueSerializerCallbackTest {
    @ParameterizedTest
    @ValueSource(strings = {"getter", "setter", "creator", "setter-roundtrip", "creator-roundtrip"})
    void interruptedApplicationCallbacksRetainCancellation(String boundary) {
        Thread.interrupted();
        CALLBACK_FAILURE.set(new InterruptedException("callback interrupted"));
        try {
            assertThatThrownBy(() -> invokeCallbackBoundary(boundary))
                .isInstanceOf(IllegalArgumentException.class)
                .isNotInstanceOf(InvalidDurableStateException.class)
                .hasRootCauseInstanceOf(InterruptedException.class);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            CALLBACK_FAILURE.remove();
            Thread.interrupted();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"getter", "setter", "creator", "setter-roundtrip", "creator-roundtrip"})
    void historicalInterruptedCauseIsNotCancellation(String boundary) {
        Thread.interrupted();
        CALLBACK_FAILURE.set(new IllegalStateException("business rejection", new InterruptedException("history")));
        try {
            assertThatThrownBy(() -> invokeCallbackBoundary(boundary))
                .isInstanceOf(IllegalArgumentException.class)
                .isNotInstanceOf(InvalidDurableStateException.class)
                .hasStackTraceContaining("business rejection");
            assertThat(Thread.currentThread().isInterrupted()).isFalse();
        } finally {
            CALLBACK_FAILURE.remove();
            Thread.interrupted();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"getter", "setter", "creator", "setter-roundtrip", "creator-roundtrip"})
    void fatalApplicationCallbackEscapesUnchanged(String boundary) {
        Thread.interrupted();
        AssertionError failure = new AssertionError("fatal callback");
        CALLBACK_FAILURE.set(failure);
        try {
            assertThatThrownBy(() -> invokeCallbackBoundary(boundary)).isSameAs(failure);
            assertThat(Thread.currentThread().isInterrupted()).isFalse();
        } finally {
            CALLBACK_FAILURE.remove();
            Thread.interrupted();
        }
    }

    private static void invokeCallbackBoundary(String boundary) {
        switch (boundary) {
            case "getter" -> serializerForValue(CallbackGetter.class.getName())
                .encode(ContinuationSnapshot.start(Map.of("value", new CallbackGetter())));
            case "setter" -> serializerForResultValue(CallbackSetter.class.getName())
                .decodeProcessResult(bytes("{\"value\":{\"value\":\"x\"}}"));
            case "creator" -> serializerForResultValue(CallbackCreator.class.getName())
                .decodeProcessResult(bytes("{\"value\":{\"value\":\"x\"}}"));
            case "setter-roundtrip" -> serializerForResultValue(CallbackSetter.class.getName())
                .encodeProcessResult(Map.of("value", new CallbackSetter()));
            case "creator-roundtrip" -> serializerForResultValue(CallbackCreator.class.getName())
                .encodeProcessResult(Map.of("value", new CallbackCreator("x", true)));
            default -> throw new AssertionError("Unknown callback boundary: " + boundary);
        }
    }

    private static final ThreadLocal<Throwable> CALLBACK_FAILURE = new ThreadLocal<>();

    private static void failCallback() throws InterruptedException {
        Throwable failure = CALLBACK_FAILURE.get();
        if (failure instanceof InterruptedException interrupted) {
            throw interrupted;
        }
        if (failure instanceof RuntimeException runtime) {
            throw runtime;
        }
        if (failure instanceof Error error) {
            throw error;
        }
        throw new AssertionError("Callback failure was not configured");
    }

    public static final class CallbackGetter {
        public String getValue() throws InterruptedException {
            failCallback();
            return "x";
        }

        public void setValue(String value) {}
    }

    public static final class CallbackSetter {
        public String getValue() {
            return "x";
        }

        public void setValue(String value) throws InterruptedException {
            failCallback();
        }
    }

    public static final class CallbackCreator {
        public String value;

        public CallbackCreator() throws InterruptedException {
            failCallback();
        }

        private CallbackCreator(String value, boolean fixture) {
            this.value = value;
        }
    }
}
