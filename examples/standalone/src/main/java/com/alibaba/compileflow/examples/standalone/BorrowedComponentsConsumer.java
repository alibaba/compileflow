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
package com.alibaba.compileflow.examples.standalone;

import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import javax.tools.ToolProvider;

/**
 * Public JAR consumer of exact host-owned objects; no Spring or Core implementation APIs.
 */
public final class BorrowedComponentsConsumer {
    private BorrowedComponentsConsumer() {
    }

    public static void main(String[] args) throws Exception {
        require(args.length == 0, "No arguments are expected");
        require(ToolProvider.getSystemJavaCompiler() != null, "Use a full JDK with jdk.compiler");
        Path application = jarOf(BorrowedComponentsConsumer.class);
        require(application.equals(jarOf(BusinessObject.class)), "Business objects must come from the application JAR");
        require(!application.equals(jarOf(ProcessEngine.class)), "API must come from its independent SDK JAR");
        System.out.println("CF_BORROWED_COMPONENT_APPLICATION=" + application.toUri());
        System.out.println("CF_BORROWED_COMPONENT_API=" + jarOf(ProcessEngine.class).toUri());
        for (ProcessRuntimeMode mode : ProcessRuntimeMode.values()) {
            run(mode, application);
        }
        System.out.println("CF_BORROWED_COMPONENT_SUCCESS modes=2 borrowedEngines=4 disabledEngines=2 actions=6");
    }

    @SuppressWarnings("try")
    private static void run(ProcessRuntimeMode mode, Path application) throws Exception {
        BusinessObject first = new BusinessObject("first");
        BusinessObject second = new BusinessObject("second");
        Components firstComponents = new Components(first);
        Components secondComponents = new Components(second);
        ProcessEngineConfig config = ProcessEngineConfig
            .builder()
            .runtimeMode(mode)
            .classLoader(BorrowedComponentsConsumer.class.getClassLoader())
            .build();
        try (ProcessEngine a = ProcessEngineFactory.create(config, firstComponents);
                ProcessEngine b = ProcessEngineFactory.create(config, secondComponents)) {
            require(!application.equals(jarOf(a.getClass())), "Engine must come from its independent SDK JAR");
            require(jarOf(a.getClass()).equals(jarOf(b.getClass())), "Both engines must use the same SDK artifact");
            System.out.println("CF_BORROWED_COMPONENT_ENGINE " + mode + "=" + jarOf(a.getClass()).toUri());
            require(first.calls.get() == 0 && second.calls.get() == 0, "Assembly called a business method");
            require(Map.of("result", "first:1").equals(a.execute(definition(), Map.of()).orElseThrow()),
                    "First binding differs");
            require(Map.of("result", "second:1").equals(b.execute(definition(), Map.of()).orElseThrow()),
                    "Second binding differs");
            a.close();
            require(first.closed.get() == 0 && firstComponents.closed.get() == 0,
                    "Closing the first engine closed borrowed objects");
            require(Map.of("result", "second:2").equals(b.execute(definition(), Map.of()).orElseThrow()),
                    "Second engine lost its original binding");
        }
        require(first.calls.get() == 1 && second.calls.get() == 2, "A call used the wrong existing object");
        require(first.closed.get() == 0 && second.closed.get() == 0 && firstComponents.closed.get() == 0
                && secondComponents.closed.get() == 0, "An engine closed a borrowed resolver or business object");
        try (ProcessEngine defaults = ProcessEngineFactory.create(config)) {
            var unavailable = defaults.execute(definition(), Map.of());
            require(!unavailable.isSuccess()
                    && ErrorCode.CF_CONFIG_003.getCode().equals(unavailable.getError().getCode()),
                    "The default Factory unexpectedly resolved a host object");
        }
        System.out.println(
                "CF_BORROWED_COMPONENT_CASE " + mode + " firstCalls=1 secondCalls=2 borrowedClosed=0 disabled=CF_CONFIG_003");
    }

    private static ProcessDefinition definition() {
        return ProcessDefinition.inline(ProcessModelType.TBBPM, "standalone.borrowed.components",
                """
                <bpm code="standalone.borrowed.components">
                  <var name="result" dataType="java.lang.String" inOutType="return"/>
                  <start id="start"><transition to="call"/></start>
                  <autoTask id="call">
                    <action type="bean" bean="business" class="%s" method="value">
                      <output dataType="java.lang.String" target="result"/>
                    </action>
                    <transition to="end"/>
                  </autoTask>
                  <end id="end"/>
                </bpm>
                """
                    .formatted(BusinessObject.class.getName()));
    }

    private static final class Components implements ProcessComponentResolver, AutoCloseable {
        private final BusinessObject value;
        private final AtomicInteger closed = new AtomicInteger();

        private Components(BusinessObject value) {
            this.value = value;
        }

        @Override
        public <T> T resolve(String name, Class<T> requiredType) {
            return "business".equals(name) && requiredType.isInstance(value)
                    ? requiredType.cast(value)
                    : ProcessComponentResolver.disabled().resolve(name, requiredType);
        }

        @Override
        public void close() {
            closed.incrementAndGet();
        }
    }

    /**
     * Application-owned state; intentionally has no no-argument constructor.
     */
    public static final class BusinessObject implements AutoCloseable {
        private final String identity;
        private final AtomicInteger calls = new AtomicInteger();
        private final AtomicInteger closed = new AtomicInteger();

        public BusinessObject(String identity) {
            this.identity = identity;
        }

        public String value() {
            return identity + ":" + calls.incrementAndGet();
        }

        @Override
        public void close() {
            closed.incrementAndGet();
        }
    }

    private static Path jarOf(Class<?> type) throws Exception {
        Path path = Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toRealPath();
        require(Files.isRegularFile(path) && path.getFileName().toString().endsWith(".jar"),
                "Expected packaged JAR for " + type.getName());
        return path;
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
