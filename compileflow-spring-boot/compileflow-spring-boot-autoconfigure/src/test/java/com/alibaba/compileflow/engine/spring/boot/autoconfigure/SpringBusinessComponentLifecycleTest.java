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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.common.extension.ExtensionResources;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessResult;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.DefaultProcessEngine;
import com.alibaba.compileflow.engine.core.assembly.EngineAssembly;
import com.alibaba.compileflow.engine.core.routing.AliasAdmission;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.MockedStatic;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.beans.factory.SmartFactoryBean;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.server.GracefulShutdownCallback;
import org.springframework.boot.web.server.GracefulShutdownResult;
import org.springframework.boot.web.server.WebServer;
import org.springframework.boot.web.server.context.WebServerGracefulShutdownLifecycle;
import org.springframework.context.ApplicationContext;
import org.springframework.context.Lifecycle;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.SimpleApplicationEventMulticaster;
import org.springframework.context.support.AbstractApplicationContext;
import org.springframework.context.support.GenericApplicationContext;

public class SpringBusinessComponentLifecycleTest {
    @ParameterizedTest
    @MethodSource("contexts")
    void contextCloseDrainsBeforeDestroyingLateAliasedBusinessBeans(ProcessRuntimeMode mode, boolean injectEngine,
            boolean asynchronousEvents) {
        Probe probe = new Probe();
        runner()
            .withPropertyValues("compileflow.engine.runtime-mode=" + mode)
            .withBean(Probe.class, () -> probe)
            .withBean(WebServerGracefulShutdownLifecycle.class, () -> webServerLifecycle(probe))
            .withBean(AbstractApplicationContext.APPLICATION_EVENT_MULTICASTER_BEAN_NAME, SimpleApplicationEventMulticaster.class, () -> multicaster(
                    asynchronousEvents))
            .withUserConfiguration(CompanionBeans.class,
                    injectEngine ? EngineDependentComponent.class : IndependentComponent.class)
            .run(context -> {
                assertThat(context).hasNotFailed();
                ProcessEngine engine = context.getBean(ProcessEngine.class);
                assertThat(context.getBeanFactory().containsSingleton("lateComponent")).isFalse();
                assertThat(context.getBeanFactory().containsSingleton("lateCompanion")).isFalse();
                ExecutorService callers = Executors.newFixedThreadPool(2);
                try {
                    Future<ProcessResult<Map<String, Object>>> action = callers.submit(() -> engine.execute(definition("s"
                                    + "pring.borrowed-lifecycle", "componentAlias", BorrowedComponent.class), Map.of()));
                    assertThat(probe.entered.await(10, TimeUnit.SECONDS)).isTrue();
                    assertThat(probe.engineInjected.get()).isEqualTo(injectEngine);
                    // This second lookup creates C after B and exposes E/B destruction cycles.
                    assertThat(engine
                        .execute(definition("spring.borrowed-companion", "lateCompanion", BorrowedCompanion.class),
                                Map.of())
                        .orElseThrow())
                        .containsEntry("result", "ready");

                    Future<?> shutdown = callers.submit(context::close);
                    awaitClosingAdmission(engine);
                    assertThat(probe.webAdmissionClosed.get()).as("HTTP admission closes before engine draining").isTrue();
                    assertThat(probe.closed.get()).isFalse();
                    assertThat(probe.companionClosed.get()).isFalse();
                    assertThat(shutdown.isDone()).isFalse();

                    probe.release.countDown();
                    assertThat(action.get(10, TimeUnit.SECONDS).orElseThrow()).containsEntry("result", "ready");
                    shutdown.get(10, TimeUnit.SECONDS);
                    assertThat(probe.events).hasSize(3).startsWith("action-exit");
                    assertThat(probe.closed.get()).isTrue();
                    assertThat(probe.companionClosed.get()).isTrue();
                } finally {
                    probe.release.countDown();
                    callers.shutdownNow();
                    assertThat(callers.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
                }
            });
    }

    @ParameterizedTest
    @MethodSource("shutdownBoundaries")
    void contextCloseKeepsBusinessBeansUntilPhysicalExit(ProcessRuntimeMode mode, boolean interruptClose) {
        assertPhysicalShutdown(mode, interruptClose, false);
    }

    @ParameterizedTest
    @MethodSource("shutdownBoundaries")
    void contextCloseJoinsAnEarlierBoundedClose(ProcessRuntimeMode mode, boolean interruptClose) {
        assertPhysicalShutdown(mode, interruptClose, true);
    }

    private void assertPhysicalShutdown(ProcessRuntimeMode mode, boolean interruptClose, boolean closeBeforeContext) {
        Probe probe = new Probe();
        runner()
            .withPropertyValues("compileflow.engine.runtime-mode=" + mode, "compileflow.engine.shutdown.timeout=50ms")
            .withBean(Probe.class, () -> probe)
            .withUserConfiguration(IndependentComponent.class)
            .run(context -> {
                ProcessEngine engine = context.getBean(ProcessEngine.class);
                AtomicBoolean interruptedAtReturn = new AtomicBoolean();
                context.addApplicationListener(event -> {
                    if (event instanceof ContextClosedEvent && interruptClose) {
                        // Interrupt only after Spring has entered its shutdown lock.
                        Thread.currentThread().interrupt();
                    }
                });
                ExecutorService callers = Executors.newFixedThreadPool(2);
                try {
                    Future<ProcessResult<Map<String, Object>>> action = callers.submit(() -> engine.execute(definition("s"
                                    + "pring.physical-exit", "componentAlias", BorrowedComponent.class), Map.of()));
                    assertThat(probe.entered.await(10, TimeUnit.SECONDS)).isTrue();
                    if (closeBeforeContext) {
                        Future<?> earlierClose = callers.submit(() -> {
                            if (interruptClose) {
                                Thread.currentThread().interrupt();
                            }
                            try {
                                assertThatThrownBy(engine::close)
                                    .isInstanceOf(IllegalStateException.class)
                                    .hasMessageContaining(interruptClose ? "Interrupted" : "shutdown budget");
                                assertThat(Thread.currentThread().isInterrupted()).isEqualTo(interruptClose);
                            } finally {
                                Thread.interrupted();
                            }
                        });
                        earlierClose.get(10, TimeUnit.SECONDS);
                        assertThat(probe.closed.get()).isFalse();
                    }
                    Future<?> shutdown = callers.submit(() -> {
                        context.getSourceApplicationContext().close();
                        interruptedAtReturn.set(Thread.currentThread().isInterrupted());
                    });
                    awaitClosingAdmission(engine);
                    boolean returnedBeforeExit;
                    try {
                        shutdown.get(500, TimeUnit.MILLISECONDS);
                        returnedBeforeExit = true;
                    } catch (TimeoutException stillDraining) {
                        returnedBeforeExit = false;
                    }
                    boolean destroyedBeforeExit = probe.closed.get();
                    probe.release.countDown();
                    ProcessResult<Map<String, Object>> result = action.get(10, TimeUnit.SECONDS);
                    shutdown.get(10, TimeUnit.SECONDS);
                    assertThat(destroyedBeforeExit).as("Spring must retain a business bean while its action is running").isFalse();
                    assertThat(returnedBeforeExit).as("Spring close joins the physical engine shutdown").isFalse();
                    assertThat(result.orElseThrow()).containsEntry("result", "ready");
                    assertThat(probe.events).containsExactly("action-exit", "business-close");
                    assertThat(interruptedAtReturn.get()).isEqualTo(interruptClose);
                } finally {
                    probe.release.countDown();
                    callers.shutdownNow();
                    assertThat(callers.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
                }
            });
    }

    private static Stream<Arguments> shutdownBoundaries() {
        return Stream
            .of(ProcessRuntimeMode.values())
            .flatMap(mode -> Stream
                .of(false, true)
                .map(interrupt -> Arguments.of(mode, interrupt)));
    }

    @Test
    void foreignCloseEventsLeaveTheEngineUsable() {
        runner().run(context -> {
            ProcessEngine engine = context.getBean(ProcessEngine.class);
            try (GenericApplicationContext child = new GenericApplicationContext(context)) {
                child.refresh();
            }
            assertThat(engine.execute(emptyDefinition(), Map.of()).orElseThrow()).isEmpty();
        });
    }

    @Test
    void contextPauseAndRestartKeepTheOwnedEngineUsable() {
        runner().run(context -> {
            ProcessEngine engine = context.getBean(ProcessEngine.class);
            context.pause();
            assertThat(engine.execute(emptyDefinition(), Map.of()).orElseThrow()).isEmpty();
            context.restart();
            assertThat(context.getBean(ProcessEngine.class)).isSameAs(engine);
            assertThat(engine.execute(emptyDefinition(), Map.of()).orElseThrow()).isEmpty();
        });
    }

    @Test
    void contextStopClosesEngineAdmission() {
        runner().run(context -> {
            ProcessEngine engine = context.getBean(ProcessEngine.class);
            context.stop();
            assertThatThrownBy(() -> engine.runtime().unload()).isInstanceOf(IllegalStateException.class);
            context.close();
        });
    }

    @Test
    void concurrentContextCloseWaitsForAnAlreadyDrainingEngine() {
        Probe probe = new Probe();
        CountDownLatch engineCloseEntered = new CountDownLatch(1);
        CountDownLatch releaseEngineClose = new CountDownLatch(1);
        CountDownLatch contextClosePublished = new CountDownLatch(1);
        DefaultProcessEngine engine = mock(DefaultProcessEngine.class);
        doAnswer(invocation -> {
            engineCloseEntered.countDown();
            if (!releaseEngineClose.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Engine close release was not signalled");
            }
            return null;
        }).when(engine).closeAndAwaitTermination();
        try (MockedStatic<EngineAssembly> assembly = mockStatic(EngineAssembly.class)) {
            assembly
                .when(() -> EngineAssembly.create(any(), any()))
                .thenReturn(engine);
            runner()
                .withBean(Probe.class, () -> probe)
                .withUserConfiguration(EngineDependentComponent.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    context.getBean("componentAlias");
                    context.addApplicationListener(event -> {
                        if (event instanceof ContextClosedEvent) {
                            contextClosePublished.countDown();
                        }
                    });
                    ExecutorService callers = Executors.newFixedThreadPool(2);
                    try {
                        Future<?> stopping = callers.submit(context::stop);
                        assertThat(engineCloseEntered.await(10, TimeUnit.SECONDS)).isTrue();
                        Future<?> closing = callers.submit(context::close);
                        assertThat(contextClosePublished.await(10, TimeUnit.SECONDS)).isTrue();
                        assertThatThrownBy(() -> closing.get(200, TimeUnit.MILLISECONDS)).isInstanceOf(
                                TimeoutException.class);
                        assertThat(probe.closed.get()).isFalse();
                        releaseEngineClose.countDown();
                        stopping.get(10, TimeUnit.SECONDS);
                        closing.get(10, TimeUnit.SECONDS);
                        assertThat(probe.closed.get()).isTrue();
                        verify(engine).closeAndAwaitTermination();
                    } finally {
                        releaseEngineClose.countDown();
                        callers.shutdownNow();
                        assertThat(callers.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
                    }
                });
        }
    }

    @Test
    void contextStopClosesTheOwnedEngineOnceAndRestartDoesNotRecreateIt() {
        DefaultProcessEngine engine = mock(DefaultProcessEngine.class);
        try (MockedStatic<EngineAssembly> assembly = mockStatic(EngineAssembly.class)) {
            assembly
                .when(() -> EngineAssembly.create(any(), any()))
                .thenReturn(engine);
            runner().run(context -> {
                assertThat(context).hasNotFailed();
                context.stop();
                verify(engine).closeAndAwaitTermination();
                assertThatThrownBy(context::start).hasRootCauseMessage("ProcessEngine factory is closed");
                context.close();
                verify(engine).closeAndAwaitTermination();
                assembly.verify(() -> EngineAssembly.create(any(), any()));
            });
            verify(engine).closeAndAwaitTermination();
        }
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void anEngineCloseFailureDoesNotSkipLaterLifecycleOwners(CapturedOutput output) {
        DefaultProcessEngine failingEngine = mock(DefaultProcessEngine.class);
        Lifecycle nextOwner = mock(Lifecycle.class);
        when(nextOwner.isRunning()).thenReturn(true);
        IllegalStateException failure = new IllegalStateException("shutdown-message-secret",
                new UnsupportedOperationException("shutdown-cause-secret"));
        failure.addSuppressed(new IllegalArgumentException("shutdown-suppressed-secret"));
        doThrow(failure).when(failingEngine).closeAndAwaitTermination();
        try (MockedStatic<EngineAssembly> assembly = mockStatic(EngineAssembly.class)) {
            assembly
                .when(() -> EngineAssembly.create(any(), any()))
                .thenReturn(failingEngine);
            runner()
                .withBean("nextOwner", Lifecycle.class, () -> nextOwner)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    context.close();
                    var shutdownOrder = inOrder(failingEngine, nextOwner);
                    shutdownOrder.verify(failingEngine).closeAndAwaitTermination();
                    shutdownOrder.verify(nextOwner).stop();
                    verify(failingEngine).closeAndAwaitTermination();
                    assertThat(output)
                        .contains("diagnostic=", "java.lang.IllegalStateException",
                                "java.lang.UnsupportedOperationException")
                        .doesNotContain("shutdown-message-secret", "shutdown-cause-secret", "shutdown-suppressed-secret");
                });
        }
    }

    @Test
    void startupFailureClosesTheCreatedEngineWithoutACloseEvent() {
        DefaultProcessEngine engine = mock(DefaultProcessEngine.class);
        try (MockedStatic<EngineAssembly> assembly = mockStatic(EngineAssembly.class)) {
            assembly
                .when(() -> EngineAssembly.create(any(), any()))
                .thenReturn(engine);
            runner()
                .withUserConfiguration(FailingStartup.class)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasRootCauseMessage("startup failed after engine creation");
                    verify(engine).closeAndAwaitTermination();
                });
        }
    }

    @Test
    void failedRefreshClosesTheEngineBeforeItsBorrowedConfigurationResource() {
        RefreshShutdownProbe probe = new RefreshShutdownProbe();
        runner()
            .withBean(RefreshShutdownProbe.class, () -> probe)
            .withUserConfiguration(FailedRefreshWithBorrowedResource.class)
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).hasRootCauseMessage("startup failed after borrowing resource");
                assertThat(probe.engine).isNotNull();
                assertThat(probe.resourceClosed).isTrue();
                assertThat(probe.engineClosedBeforeResource).isTrue();
            });
    }

    @Test
    void factoryPostProcessingFailureDoesNotCreateAnEngine() {
        try (MockedStatic<EngineAssembly> assembly = mockStatic(EngineAssembly.class)) {
            runner()
                .withBean(BeanPostProcessor.class, () -> rejectAfterInitialization("processEngine", FactoryBean.class))
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasRootCauseMessage("expected initialization failure");
                    assembly.verifyNoInteractions();
                });
        }
    }

    @Test
    void productPostProcessingFailureClosesTheCreatedEngine() {
        DefaultProcessEngine engine = mock(DefaultProcessEngine.class);
        try (MockedStatic<EngineAssembly> assembly = mockStatic(EngineAssembly.class)) {
            assembly
                .when(() -> EngineAssembly.create(any(), any()))
                .thenReturn(engine);
            runner()
                .withBean(BeanPostProcessor.class, () -> rejectAfterInitialization("processEngine", ProcessEngine.class))
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasRootCauseMessage("expected initialization failure");
                    verify(engine).closeAndAwaitTermination();
                });
            verify(engine).closeAndAwaitTermination();
        }
    }

    @Test
    void destroyBeforeProductCreationDoesNotCreateAnEngine() throws Exception {
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        try (MockedStatic<EngineAssembly> assembly = mockStatic(EngineAssembly.class)) {
            SmartFactoryBean<ProcessEngine> factory = new CompileFlowEngineAutoConfiguration()
                .processEngine(ProcessEngineConfig.defaults(), beans.getBeanProvider(LocalRoutingState.class),
                        beans.getBeanProvider(AliasAdmission.class), mock(ConfigurableApplicationContext.class));
            ((DisposableBean) factory).destroy();
            assertThatThrownBy(factory::getObject).isInstanceOf(IllegalStateException.class).hasMessageContaining(
                    "closed");
            assembly.verifyNoInteractions();
        }
    }

    private static BeanPostProcessor rejectAfterInitialization(String rejectedName, Class<?> rejectedType) {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (rejectedName.equals(beanName) && rejectedType.isInstance(bean)) {
                    throw new IllegalStateException("expected initialization failure");
                }
                return bean;
            }
        };
    }

    private static ApplicationContextRunner runner() {
        return new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(CompileFlowEnginePropertiesAutoConfiguration.class,
                    CompileFlowEngineAutoConfiguration.class));
    }

    private static WebServerGracefulShutdownLifecycle webServerLifecycle(Probe probe) {
        WebServer webServer = mock(WebServer.class);
        doAnswer(invocation -> {
            probe.webAdmissionClosed.set(true);
            invocation.<GracefulShutdownCallback>getArgument(0).shutdownComplete(GracefulShutdownResult.IDLE);
            return null;
        }).when(webServer).shutDownGracefully(any());
        return new WebServerGracefulShutdownLifecycle(webServer);
    }

    private static SimpleApplicationEventMulticaster multicaster(boolean asynchronous) {
        SimpleApplicationEventMulticaster multicaster = new SimpleApplicationEventMulticaster();
        if (asynchronous) {
            // An Executor may queue work indefinitely; synchronous shutdown must bypass it.
            ConcurrentLinkedQueue<Runnable> queued = new ConcurrentLinkedQueue<>();
            multicaster.setTaskExecutor(queued::add);
        }
        return multicaster;
    }

    private static Stream<Arguments> contexts() {
        return Stream
            .of(ProcessRuntimeMode.values())
            .flatMap(mode -> Stream
                .of(false, true)
                .flatMap(inject -> Stream
                    .of(false, true)
                    .map(async -> Arguments.of(mode, inject, async))));
    }

    private static void awaitClosingAdmission(ProcessEngine engine) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            try {
                engine.runtime().unload();
            } catch (IllegalStateException closing) {
                return;
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
        throw new AssertionError("Context shutdown did not close engine admission");
    }

    private static ProcessDefinition emptyDefinition() {
        return ProcessDefinition.inline(ProcessModelType.TBBPM, "spring.empty",
                "<bpm code=\"spring.empty\"><start id=\"start\"><transition to=\"end\"/></start>" + "<end id=\"end\"/></bpm>");
    }

    private static ProcessDefinition definition(String code, String bean, Class<?> type) {
        return ProcessDefinition.inline(ProcessModelType.TBBPM, code,
                """
                <bpm code="%s">
                    <var name="result" dataType="java.lang.String" inOutType="return"/>
                    <start id="start"><transition to="call"/></start>
                    <autoTask id="call">
                        <action type="bean" bean="%s" class="%s" method="value">
                            <output dataType="java.lang.String" target="result"/>
                        </action>
                        <transition to="end"/>
                    </autoTask>
                    <end id="end"/>
                </bpm>
                """
                    .formatted(code, bean, type.getName()));
    }

    private static final class Probe {
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final AtomicBoolean closed = new AtomicBoolean();
        private final AtomicBoolean webAdmissionClosed = new AtomicBoolean();
        private final AtomicBoolean companionClosed = new AtomicBoolean();
        private final AtomicBoolean engineInjected = new AtomicBoolean();
        private final List<String> events = new CopyOnWriteArrayList<>();
    }

    public static final class BorrowedComponent implements AutoCloseable {
        private final Probe probe;
        private final ApplicationContext context;

        private BorrowedComponent(Probe probe, ApplicationContext context) {
            this.probe = probe;
            this.context = context;
        }

        public String value() throws InterruptedException {
            probe.entered.countDown();
            if (!probe.release.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Action release was not signalled");
            }
            if (probe.closed.get() || context.getBean("componentAlias") != this) {
                throw new IllegalStateException("Business component was unavailable during engine draining");
            }
            probe.events.add("action-exit");
            return "ready";
        }

        @Override
        public void close() {
            probe.closed.set(true);
            probe.events.add("business-close");
        }
    }

    public static final class BorrowedCompanion implements AutoCloseable {
        private final Probe probe;

        private BorrowedCompanion(Probe probe) {
            this.probe = probe;
        }

        public String value() {
            return "ready";
        }

        @Override
        public void close() {
            probe.companionClosed.set(true);
            probe.events.add("companion-close");
        }
    }

    private static final class RefreshShutdownProbe {
        private ProcessEngine engine;
        private boolean resourceClosed;
        private boolean engineClosedBeforeResource;
    }

    private static final class BorrowedRefreshResource implements AutoCloseable {
        private final RefreshShutdownProbe probe;

        private BorrowedRefreshResource(RefreshShutdownProbe probe) {
            this.probe = probe;
        }

        @Override
        public void close() {
            try {
                probe.engine.runtime().unload();
            } catch (IllegalStateException closed) {
                probe.engineClosedBeforeResource = true;
            } finally {
                probe.resourceClosed = true;
            }
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class FailedRefreshWithBorrowedResource {
        @Bean(destroyMethod = "close")
        @Lazy
        BorrowedRefreshResource borrowedRefreshResource(RefreshShutdownProbe probe) {
            return new BorrowedRefreshResource(probe);
        }

        @Bean
        @Lazy
        ProcessEngineConfig processEngineConfig(BorrowedRefreshResource resource) {
            return ProcessEngineConfig
                .builder()
                .extensionResources(ExtensionResources
                    .builder()
                    .bind(BorrowedRefreshResource.class, resource)
                    .build())
                .build();
        }

        @Bean
        Object failAfterBorrowingResource(ProcessEngine engine, RefreshShutdownProbe probe) {
            probe.engine = engine;
            throw new IllegalStateException("startup failed after borrowing resource");
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class FailingStartup {
        @Bean
        Object failAfterEngineCreation(ProcessEngine engine) {
            throw new IllegalStateException("startup failed after engine creation");
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class IndependentComponent {
        @Bean(name = {"lateComponent", "componentAlias"}, destroyMethod = "close")
        @Lazy
        BorrowedComponent lateComponent(Probe probe, ApplicationContext context) {
            return new BorrowedComponent(probe, context);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class EngineDependentComponent {
        @Bean(name = {"lateComponent", "componentAlias"}, destroyMethod = "close")
        @Lazy
        BorrowedComponent lateComponent(Probe probe, ApplicationContext context, ProcessEngine engine) {
            probe.engineInjected.set(engine != null);
            return new BorrowedComponent(probe, context);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class CompanionBeans {
        @Bean(destroyMethod = "close")
        @Lazy
        BorrowedCompanion lateCompanion(Probe probe) {
            return new BorrowedCompanion(probe);
        }
    }
}
