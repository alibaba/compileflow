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
package com.alibaba.compileflow.durable.spring.boot.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import com.alibaba.compileflow.durable.api.DurableProcessEngine.WorkerState;
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngine;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineConfig;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineFactory;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.mockito.MockedStatic;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.beans.factory.SmartFactoryBean;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.server.GracefulShutdownCallback;
import org.springframework.boot.web.server.GracefulShutdownResult;
import org.springframework.boot.web.server.WebServer;
import org.springframework.boot.web.server.context.WebServerGracefulShutdownLifecycle;
import org.springframework.context.Lifecycle;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.SimpleApplicationEventMulticaster;
import org.springframework.context.support.AbstractApplicationContext;
import org.springframework.context.support.DefaultLifecycleProcessor;
import org.springframework.context.support.GenericApplicationContext;

public class DurableSpringBusinessComponentLifecycleTest {
    @ParameterizedTest
    @MethodSource("contexts")
    void contextCloseClosesTheOwningEngineBeforeItsLateBusinessBeans(String requestedName, boolean asynchronousEvents) {
        Probe probe = new Probe();
        AtomicReference<ProcessComponentResolver> components = new AtomicReference<>();
        try (MockedStatic<DurableProcessEngineFactory> factory =
                mockStatic(DurableProcessEngineFactory.class, CALLS_REAL_METHODS)) {
            factory
                .when(() -> DurableProcessEngineFactory.create(any(DurableProcessEngineConfig.class),
                        any(ProcessComponentResolver.class)))
                .thenAnswer(invocation -> {
                    components.set(invocation.getArgument(1));
                    return invocation.callRealMethod();
                });
            runner()
                .withBean(Probe.class, () -> probe)
                .withBean(AbstractApplicationContext.APPLICATION_EVENT_MULTICASTER_BEAN_NAME, SimpleApplicationEventMulticaster.class, () -> multicaster(
                        asynchronousEvents))
                .withUserConfiguration(LateBusinessBeans.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    context.getBean(DurableProcessEngine.class);
                    assertThat(context.getBeanFactory().containsSingleton("lateBusiness")).isFalse();
                    assertThat(context.getBeanFactory().containsSingleton("lateCompanion")).isFalse();
                    BorrowedBusiness component = components.get().resolve(requestedName, BorrowedBusiness.class);
                    assertThat(components.get().resolve("businessAlias", BorrowedBusiness.class)).isSameAs(component);
                    // Resolve C after B through the actual adapter, not directly through the context.
                    components.get().resolve("lateCompanion", BorrowedCompanion.class);
                    assertThat(probe.closed.get()).isFalse();
                    context.close();
                    assertThat(probe.closed.get()).isTrue();
                    assertThat(probe.companionClosed.get()).isTrue();
                    assertThat(probe.engineClosedBeforeBusiness.get()).isTrue();
                });
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void contextClosesWebAdmissionBeforeDrainingTheOwningEngine(boolean asynchronousEvents) {
        WebServer webServer = mock(WebServer.class);
        AtomicBoolean webAdmissionClosed = new AtomicBoolean();
        doAnswer(invocation -> {
            webAdmissionClosed.set(true);
            invocation.<GracefulShutdownCallback>getArgument(0).shutdownComplete(GracefulShutdownResult.IDLE);
            return null;
        }).when(webServer).shutDownGracefully(any());
        DefaultDurableProcessEngine engine = mock(DefaultDurableProcessEngine.class);
        AtomicBoolean drainStartedAfterAdmission = new AtomicBoolean();
        doAnswer(invocation -> {
            drainStartedAfterAdmission.set(webAdmissionClosed.get());
            return null;
        }).when(engine).closeAndAwaitTermination();
        try (MockedStatic<DurableProcessEngineFactory> factory = mockStatic(DurableProcessEngineFactory.class)) {
            factory
                .when(() -> DurableProcessEngineFactory.create(any(DurableProcessEngineConfig.class),
                        any(ProcessComponentResolver.class)))
                .thenReturn(engine);
            runner()
                .withBean(AbstractApplicationContext.APPLICATION_EVENT_MULTICASTER_BEAN_NAME, SimpleApplicationEventMulticaster.class, () -> multicaster(
                        asynchronousEvents))
                .withBean(WebServerGracefulShutdownLifecycle.class, () -> new WebServerGracefulShutdownLifecycle(
                        webServer))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    context.close();
                    assertThat(webAdmissionClosed).isTrue();
                    assertThat(drainStartedAfterAdmission)
                        .as("HTTP admission must close before the owning engine starts draining")
                        .isTrue();
                    verify(engine).closeAndAwaitTermination();
                });
        }
    }

    @Test
    void foreignCloseEventsLeaveTheOwningEngineUsable() {
        runner().run(context -> {
            DurableProcessEngine engine = context.getBean(DurableProcessEngine.class);
            try (GenericApplicationContext child = new GenericApplicationContext(context)) {
                child.refresh();
            }
            engine.tooling().prepare(emptyDefinition());
        });
    }

    @Test
    void contextPauseAndRestartLeaveTheOwningEngineUsable() {
        runner().run(context -> {
            DurableProcessEngine engine = context.getBean(DurableProcessEngine.class);
            context.pause();
            engine.tooling().prepare(emptyDefinition());
            context.restart();
            assertThat(context.getBean(DurableProcessEngine.class)).isSameAs(engine);
            engine.tooling().prepare(emptyDefinition());
        });
    }

    @Test
    void contextStopClosesTheOwningEngineEvenWhenWorkersAreDisabled() {
        runner().run(context -> {
            DurableProcessEngine engine = context.getBean(DurableProcessEngine.class);
            assertThat(engine.workerState()).isEqualTo(WorkerState.DISABLED);
            context.stop();
            assertThatThrownBy(() -> engine.tooling().prepare(emptyDefinition())).isInstanceOf(
                    IllegalStateException.class);
        });
    }

    @Test
    void concurrentContextCloseWaitsForAnAlreadyDrainingEngine() {
        Probe probe = new Probe();
        CountDownLatch engineCloseEntered = new CountDownLatch(1);
        CountDownLatch releaseEngineClose = new CountDownLatch(1);
        CountDownLatch contextClosePublished = new CountDownLatch(1);
        DefaultDurableProcessEngine engine = mock(DefaultDurableProcessEngine.class);
        doAnswer(invocation -> {
            engineCloseEntered.countDown();
            if (!releaseEngineClose.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Engine close release was not signalled");
            }
            return null;
        }).when(engine).closeAndAwaitTermination();
        try (MockedStatic<DurableProcessEngineFactory> factory = mockStatic(DurableProcessEngineFactory.class)) {
            factory
                .when(() -> DurableProcessEngineFactory.create(any(DurableProcessEngineConfig.class),
                        any(ProcessComponentResolver.class)))
                .thenReturn(engine);
            runner()
                .withBean(Probe.class, () -> probe)
                .withUserConfiguration(LateBusinessBeans.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    context.getBean("lateCompanion");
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
                        assertThat(probe.companionClosed.get()).isFalse();
                        releaseEngineClose.countDown();
                        stopping.get(10, TimeUnit.SECONDS);
                        closing.get(10, TimeUnit.SECONDS);
                        assertThat(probe.companionClosed.get()).isTrue();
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
    void contextCloseKeepsBorrowedStoreUntilTimedOutWorkerActuallyExits() {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch exited = new CountDownLatch(1);
        AtomicBoolean storeClosed = new AtomicBoolean();
        AtomicBoolean closedBeforeWorkerExit = new AtomicBoolean();
        CloseableDurableStore store = mock(CloseableDurableStore.class);
        when(store.claimRun(any()))
            .thenAnswer(invocation -> {
                entered.countDown();
                try {
                    while (release.getCount() > 0L) {
                        try {
                            if (!release.await(10, TimeUnit.SECONDS)) {
                                throw new IllegalStateException("Worker release was not signalled");
                            }
                        } catch (InterruptedException ignored) {
                            // Model a borrowed Store call that outlives cooperative interruption.
                            interrupted.countDown();
                        }
                    }
                    return java.util.Optional.empty();
                } finally {
                    exited.countDown();
                }
            });
        doAnswer(invocation -> {
            closedBeforeWorkerExit.set(exited.getCount() != 0L);
            storeClosed.set(true);
            return null;
        }).when(store).close();
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(CompileFlowDurablePropertiesAutoConfiguration.class,
                    CompileFlowDurableAutoConfiguration.class))
            .withPropertyValues("compileflow.durable.enabled=true", "compileflow.durable.worker.enabled=true",
                    "compileflow.durable.worker.turn-concurrency=1",
                    "compileflow.durable.worker.effect-dispatch-concurrency=1",
                    "compileflow.durable.worker.effect-recovery-concurrency=1",
                    "compileflow.durable.shutdown.timeout=10ms", "compileflow.durable.maintenance.interval=1h")
            .withBean(CloseableDurableStore.class, () -> store, definition -> definition.setDestroyMethodName("close"))
            .withBean(AbstractApplicationContext.LIFECYCLE_PROCESSOR_BEAN_NAME, DefaultLifecycleProcessor.class, () -> {
                DefaultLifecycleProcessor lifecycle = new DefaultLifecycleProcessor();
                lifecycle.setTimeoutPerShutdownPhase(10L);
                return lifecycle;
            })
            .run(context -> {
                ExecutorService closer = Executors.newSingleThreadExecutor();
                try {
                    assertThat(context).hasNotFailed();
                    assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                    Future<?> closing = closer.submit(context::close);
                    assertThat(interrupted.await(5, TimeUnit.SECONDS)).isTrue();
                    assertThatThrownBy(() -> closing.get(200, TimeUnit.MILLISECONDS)).isInstanceOf(
                            TimeoutException.class);
                    assertThat(storeClosed).as("the borrowed Store is still in use").isFalse();
                    release.countDown();
                    closing.get(5, TimeUnit.SECONDS);
                    assertThat(storeClosed).isTrue();
                    assertThat(closedBeforeWorkerExit).isFalse();
                } finally {
                    release.countDown();
                    closer.shutdownNow();
                    assertThat(closer.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
                }
            });
    }

    @Test
    void contextStopIsTerminalAndLaterCloseDoesNotCloseTheEngineAgain() {
        WebServer webServer = mock(WebServer.class);
        AtomicBoolean webAdmissionClosed = new AtomicBoolean();
        doAnswer(invocation -> {
            webAdmissionClosed.set(true);
            invocation.<GracefulShutdownCallback>getArgument(0).shutdownComplete(GracefulShutdownResult.IDLE);
            return null;
        }).when(webServer).shutDownGracefully(any());
        DefaultDurableProcessEngine engine = mock(DefaultDurableProcessEngine.class);
        AtomicBoolean drainStartedAfterAdmission = new AtomicBoolean();
        doAnswer(invocation -> {
            drainStartedAfterAdmission.set(webAdmissionClosed.get());
            return null;
        }).when(engine).closeAndAwaitTermination();
        try (MockedStatic<DurableProcessEngineFactory> factory = mockStatic(DurableProcessEngineFactory.class)) {
            factory
                .when(() -> DurableProcessEngineFactory.create(any(DurableProcessEngineConfig.class),
                        any(ProcessComponentResolver.class)))
                .thenReturn(engine);
            runner()
                .withBean(WebServerGracefulShutdownLifecycle.class, () -> new WebServerGracefulShutdownLifecycle(
                        webServer))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    context.stop();
                    assertThat(webAdmissionClosed).isTrue();
                    assertThat(drainStartedAfterAdmission).isTrue();
                    verify(engine).closeAndAwaitTermination();
                    assertThatThrownBy(context::start).hasRootCauseMessage("DurableProcessEngine factory is closed");
                    context.close();
                    verify(engine).closeAndAwaitTermination();
                });
            verify(engine).closeAndAwaitTermination();
            factory.verify(() -> DurableProcessEngineFactory.create(any(DurableProcessEngineConfig.class),
                    any(ProcessComponentResolver.class)));
        }
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void anEngineCloseFailureDoesNotSkipLaterLifecycleOwners(CapturedOutput output) {
        DefaultDurableProcessEngine failingEngine = mock(DefaultDurableProcessEngine.class);
        IllegalStateException failure = new IllegalStateException("shutdown-message-secret",
                new UnsupportedOperationException("shutdown-cause-secret"));
        failure.addSuppressed(new IllegalArgumentException("shutdown-suppressed-secret"));
        doThrow(failure).when(failingEngine).closeAndAwaitTermination();
        Lifecycle laterOwner = mock(Lifecycle.class);
        when(laterOwner.isRunning()).thenReturn(true);
        try (MockedStatic<DurableProcessEngineFactory> factory = mockStatic(DurableProcessEngineFactory.class)) {
            factory
                .when(() -> DurableProcessEngineFactory.create(any(DurableProcessEngineConfig.class),
                        any(ProcessComponentResolver.class)))
                .thenReturn(failingEngine);
            runner()
                .withBean("laterOwner", Lifecycle.class, () -> laterOwner)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    context.close();
                    InOrder shutdown = inOrder(failingEngine, laterOwner);
                    shutdown.verify(failingEngine).closeAndAwaitTermination();
                    shutdown.verify(laterOwner).stop();
                    verify(failingEngine).closeAndAwaitTermination();
                    assertThat(output)
                        .contains("diagnostic=", "java.lang.IllegalStateException",
                                "java.lang.UnsupportedOperationException")
                        .doesNotContain("shutdown-message-secret", "shutdown-cause-secret", "shutdown-suppressed-secret");
                });
        }
    }

    @Test
    void failedCleanupDiagnosticsDoNotPreventLaterOwnersFromStopping() {
        DefaultDurableProcessEngine engine = mock(DefaultDurableProcessEngine.class);
        doThrow(new IllegalStateException("cleanup failed")).when(engine).closeAndAwaitTermination();
        Lifecycle laterOwner = mock(Lifecycle.class);
        when(laterOwner.isRunning()).thenReturn(true);
        LoggerContext loggerContext = (LoggerContext) LoggerFactory.getILoggerFactory();
        AtomicInteger diagnosticAttempts = new AtomicInteger();
        TurboFilter filter = new TurboFilter() {
            @Override
            public FilterReply decide(Marker marker, Logger logger, Level level, String format, Object[] params,
                    Throwable failure) {
                if (logger.getName().equals(CompileFlowDurableAutoConfiguration.class.getName())) {
                    diagnosticAttempts.incrementAndGet();
                    throw new IllegalStateException("diagnostic unavailable");
                }
                return FilterReply.NEUTRAL;
            }
        };
        loggerContext.addTurboFilter(filter);
        try (MockedStatic<DurableProcessEngineFactory> factory = mockStatic(DurableProcessEngineFactory.class)) {
            factory
                .when(() -> DurableProcessEngineFactory.create(any(DurableProcessEngineConfig.class),
                        any(ProcessComponentResolver.class)))
                .thenReturn(engine);
            runner()
                .withBean("laterOwner", Lifecycle.class, () -> laterOwner)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    context.close();
                    InOrder shutdown = inOrder(engine, laterOwner);
                    shutdown.verify(engine).closeAndAwaitTermination();
                    shutdown.verify(laterOwner).stop();
                    assertThat(diagnosticAttempts).hasValue(1);
                });
            verify(engine).closeAndAwaitTermination();
        } finally {
            loggerContext.getTurboFilterList().remove(filter);
        }
    }

    @Test
    void lifecycleAndDestructionCloseTheCreatedEngineOnlyOnce() {
        DefaultDurableProcessEngine engine = mock(DefaultDurableProcessEngine.class);
        try (MockedStatic<DurableProcessEngineFactory> factory = mockStatic(DurableProcessEngineFactory.class)) {
            factory
                .when(() -> DurableProcessEngineFactory.create(any(DurableProcessEngineConfig.class),
                        any(ProcessComponentResolver.class)))
                .thenReturn(engine);
            runner().run(context -> {
                assertThat(context).hasNotFailed();
                context.close();
                verify(engine).closeAndAwaitTermination();
            });
            verify(engine).closeAndAwaitTermination();
        }
    }

    @Test
    void failedRefreshClosesTheCreatedEngineWithoutAContextClosedEvent() {
        DefaultDurableProcessEngine engine = mock(DefaultDurableProcessEngine.class);
        try (MockedStatic<DurableProcessEngineFactory> factory = mockStatic(DurableProcessEngineFactory.class)) {
            factory
                .when(() -> DurableProcessEngineFactory.create(any(DurableProcessEngineConfig.class),
                        any(ProcessComponentResolver.class)))
                .thenReturn(engine);
            runner()
                .withUserConfiguration(FailedStartup.class)
                .run(context -> {
                    assertThat(context).hasFailed();
                    verify(engine).closeAndAwaitTermination();
                });
            verify(engine).closeAndAwaitTermination();
        }
    }

    @Test
    void failedRefreshClosesTheEngineBeforeItsBorrowedStore() {
        RefreshShutdownProbe probe = new RefreshShutdownProbe();
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(CompileFlowDurablePropertiesAutoConfiguration.class,
                    CompileFlowDurableAutoConfiguration.class))
            .withPropertyValues("compileflow.durable.enabled=true", "compileflow.durable.worker.enabled=false")
            .withBean(RefreshShutdownProbe.class, () -> probe)
            .withUserConfiguration(FailedRefreshWithBorrowedStore.class)
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).hasRootCauseMessage("startup failed after borrowing store");
                assertThat(probe.engine).isNotNull();
                assertThat(probe.storeClosed).isTrue();
                assertThat(probe.engineClosedBeforeStore).isTrue();
            });
    }

    @Test
    void factoryPostProcessingFailureDoesNotCreateAnEngine() {
        try (MockedStatic<DurableProcessEngineFactory> engines = mockStatic(DurableProcessEngineFactory.class)) {
            runner()
                .withBean(BeanPostProcessor.class, () -> rejectAfterInitialization("durableProcessEngine",
                        FactoryBean.class))
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasRootCauseMessage("expected initialization failure");
                    engines.verifyNoInteractions();
                });
        }
    }

    @Test
    void productPostProcessingFailureClosesTheCreatedEngine() {
        DefaultDurableProcessEngine engine = mock(DefaultDurableProcessEngine.class);
        try (MockedStatic<DurableProcessEngineFactory> engines = mockStatic(DurableProcessEngineFactory.class)) {
            engines
                .when(() -> DurableProcessEngineFactory.create(any(DurableProcessEngineConfig.class),
                        any(ProcessComponentResolver.class)))
                .thenReturn(engine);
            runner()
                .withBean(BeanPostProcessor.class, () -> rejectAfterInitialization("durableProcessEngine",
                        DurableProcessEngine.class))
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
        try (MockedStatic<DurableProcessEngineFactory> engines = mockStatic(DurableProcessEngineFactory.class)) {
            SmartFactoryBean<DefaultDurableProcessEngine> factory = new CompileFlowDurableAutoConfiguration()
                .durableProcessEngine(DurableProcessEngineConfig.builder(mock(DurableStore.class)).build(),
                        mock(ConfigurableApplicationContext.class));
            ((DisposableBean) factory).destroy();
            assertThatThrownBy(factory::getObject).isInstanceOf(IllegalStateException.class).hasMessageContaining(
                    "closed");
            engines.verifyNoInteractions();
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
            .withConfiguration(AutoConfigurations.of(CompileFlowDurablePropertiesAutoConfiguration.class,
                    CompileFlowDurableAutoConfiguration.class))
            .withPropertyValues("compileflow.durable.enabled=true", "compileflow.durable.worker.enabled=false")
            .withBean(DurableStore.class, () -> mock(DurableStore.class));
    }

    private static SimpleApplicationEventMulticaster multicaster(boolean asynchronous) {
        SimpleApplicationEventMulticaster multicaster = new SimpleApplicationEventMulticaster();
        if (asynchronous) {
            ConcurrentLinkedQueue<Runnable> queued = new ConcurrentLinkedQueue<>();
            multicaster.setTaskExecutor(queued::add);
        }
        return multicaster;
    }

    private static Stream<Arguments> contexts() {
        return Stream
            .of("lateBusiness", "businessAlias")
            .flatMap(name -> Stream
                .of(false, true)
                .map(async -> Arguments.of(name, async)));
    }

    private static ProcessDefinition emptyDefinition() {
        return ProcessDefinition.inline(ProcessModelType.TBBPM, "close-probe",
                "<bpm code=\"close-probe\"><start id=\"start\"><transition to=\"end\"/></start>" + "<end id=\"end\"/></bpm>");
    }

    private static final class Probe {
        private final AtomicBoolean closed = new AtomicBoolean();
        private final AtomicBoolean companionClosed = new AtomicBoolean();
        private final AtomicBoolean engineClosedBeforeBusiness = new AtomicBoolean();
    }

    public static final class BorrowedBusiness implements AutoCloseable {
        private final Probe probe;
        private final DurableProcessEngine engine;

        private BorrowedBusiness(Probe probe, DurableProcessEngine engine) {
            this.probe = probe;
            this.engine = engine;
        }

        @Override
        public void close() {
            try {
                engine.tooling().prepare(emptyDefinition());
            } catch (IllegalStateException stopped) {
                probe.engineClosedBeforeBusiness.set(true);
            }
            probe.closed.set(true);
        }
    }

    public static final class BorrowedCompanion implements AutoCloseable {
        private final Probe probe;

        private BorrowedCompanion(Probe probe) {
            this.probe = probe;
        }

        @Override
        public void close() {
            probe.companionClosed.set(true);
        }
    }

    private static final class RefreshShutdownProbe {
        private DurableProcessEngine engine;
        private boolean storeClosed;
        private boolean engineClosedBeforeStore;
    }

    interface CloseableDurableStore extends DurableStore, AutoCloseable {
        @Override
        void close();
    }

    @Configuration(proxyBeanMethods = false)
    static class FailedRefreshWithBorrowedStore {
        @Bean(destroyMethod = "close")
        @Lazy
        CloseableDurableStore borrowedStore(RefreshShutdownProbe probe) {
            CloseableDurableStore store = mock(CloseableDurableStore.class);
            doAnswer(invocation -> {
                try {
                    probe.engine.tooling().prepare(emptyDefinition());
                } catch (IllegalStateException closed) {
                    probe.engineClosedBeforeStore = true;
                } finally {
                    probe.storeClosed = true;
                }
                return null;
            }).when(store).close();
            return store;
        }

        @Bean
        Object failAfterBorrowingStore(DurableProcessEngine engine, RefreshShutdownProbe probe) {
            probe.engine = engine;
            throw new IllegalStateException("startup failed after borrowing store");
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class FailedStartup {
        @Bean
        Object failedAfterEngineCreation(DurableProcessEngine engine) {
            throw new IllegalStateException("expected startup failure");
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class LateBusinessBeans {
        @Bean(name = {"lateBusiness", "businessAlias"}, destroyMethod = "close")
        @Lazy
        BorrowedBusiness lateBusiness(Probe probe, DurableProcessEngine engine) {
            return new BorrowedBusiness(probe, engine);
        }

        @Bean(destroyMethod = "close")
        @Lazy
        BorrowedCompanion lateCompanion(Probe probe) {
            return new BorrowedCompanion(probe);
        }
    }
}
