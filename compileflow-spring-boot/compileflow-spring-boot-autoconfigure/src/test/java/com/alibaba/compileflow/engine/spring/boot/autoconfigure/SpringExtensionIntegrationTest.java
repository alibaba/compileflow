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
package com.alibaba.compileflow.engine.spring.boot.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessObservabilityConfig;
import com.alibaba.compileflow.common.extension.Extension;
import com.alibaba.compileflow.common.extension.ExtensionRealization;
import com.alibaba.compileflow.engine.spi.event.ProcessEvent;
import com.alibaba.compileflow.engine.spi.event.ProcessEventListener;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.annotation.Order;

class SpringExtensionIntegrationTest {
    private static final List<String> EVENTS = new CopyOnWriteArrayList<>();
    private static final List<String> CLOSED = new CopyOnWriteArrayList<>();
    @TempDir
    Path directory;

    @Test
    void declarationsControlSelectionAndLifecycleWithoutAdoptingSpringBeans() throws Exception {
        EVENTS.clear();
        CLOSED.clear();
        Path service = directory.resolve("META-INF/services/" + Extension.class.getName());
        Files.createDirectories(service.getParent());
        Files.writeString(service, LateListener.class.getName() + "\n" + IndexedListener.class.getName() + "\n");
        try (URLClassLoader loader =
                new URLClassLoader(new URL[] {directory.toUri().toURL()}, getClass().getClassLoader())) {
            ProcessEngineConfig config = ProcessEngineConfig
                .builder()
                .classLoader(loader)
                .observability(ProcessObservabilityConfig.builder().eventsAsync(false).build())
                .build();
            new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(CompileFlowEnginePropertiesAutoConfiguration.class,
                        CompileFlowEngineAutoConfiguration.class))
                .withBean(ProcessEngineConfig.class, () -> config)
                .withUserConfiguration(ListenerBeans.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    ProcessEngine engine = context.getBean(ProcessEngine.class);
                    ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, "spring-extension",
                            """
                            <bpm code="spring-extension">
                                <start id="start"><transition to="end"/></start><end id="end"/>
                            </bpm>
                            """);
                    assertThat(engine.execute(definition, Map.of()).isSuccess()).isTrue();
                    assertThat(EVENTS).containsExactly("declared", "late");
                    engine.close();
                    assertThat(CLOSED).containsExactly("declared");
                });
            assertThat(CLOSED).containsExactly("declared", "spring-bean");
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class ListenerBeans {
        @Bean(destroyMethod = "close")
        @Primary
        @Order(Integer.MIN_VALUE)
        ProcessEventListener listener() {
            ProxyFactory proxy = new ProxyFactory(new IndexedListener("spring-bean"));
            proxy.setInterfaces(ProcessEventListener.class, AutoCloseable.class);
            return (ProcessEventListener) proxy.getProxy();
        }
    }

    @ExtensionRealization(priority = 900)
    public static final class IndexedListener implements ProcessEventListener, AutoCloseable {
        private final String marker;

        public IndexedListener() {
            this("declared");
        }

        IndexedListener(String marker) {
            this.marker = marker;
        }

        @Override
        public boolean support(ProcessEvent event) {
            return event instanceof ProcessEvent.ExecutionStarted;
        }

        @Override
        public void onEvent(ProcessEvent event) {
            EVENTS.add(marker);
        }

        @Override
        public void close() {
            CLOSED.add(marker);
        }
    }

    @ExtensionRealization(priority = 100)
    public static final class LateListener implements ProcessEventListener {
        @Override
        public boolean support(ProcessEvent event) {
            return event instanceof ProcessEvent.ExecutionStarted;
        }

        @Override
        public void onEvent(ProcessEvent event) {
            EVENTS.add("late");
        }
    }
}
