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
import com.alibaba.compileflow.engine.ProcessResult;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.DefaultProcessEngine;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.SmartLifecycle;

/**
 * Real application callbacks must be rejected before a Spring owner starts or joins shutdown.
 */
public class SpringEngineFactoryReentryTest {
    @TempDir
    Path directory;

    @ParameterizedTest
    @CsvSource({"COMPILED,stop,false", "INTERPRETED,stop,false", "COMPILED,destroy,false", "INTERPRETED,destroy,false",
            "COMPILED,stop,true", "INTERPRETED,stop,true",
            "COMPILED,destroy,true", "INTERPRETED,destroy,true"})
    void rejectsCallbackCloseBeforeMutatingOwnershipOrWaitingForAnotherCloser(ProcessRuntimeMode mode, String operation,
            boolean concurrentOwner) throws Exception {
        Path output = directory.resolve(mode + "-" + operation + "-" + concurrentOwner + ".log");
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
                classpath, ProbeMain.class.getName(), mode.name(), operation, Boolean.toString(concurrentOwner))
            .redirectErrorStream(true)
            .redirectOutput(output.toFile())
            .start();
        try {
            boolean finished = process.waitFor(35, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                assertThat(process.waitFor(5, TimeUnit.SECONDS)).isTrue();
            }
            String evidence = Files.readString(output);
            assertThat(finished).withFailMessage("Child probe did not finish: %s", evidence).isTrue();
            assertThat(process.exitValue()).withFailMessage("Real callback reentry failed: %s", evidence).isZero();
            assertThat(evidence).contains("CF_ENGINE_FACTORY_REENTRY_SUCCESS");
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                assertThat(process.waitFor(5, TimeUnit.SECONDS)).isTrue();
            }
        }
    }

    /**
     * Separate JVMs make a regression in the uninterruptible owner/monitor cycle bounded.
     */
    public static final class ProbeMain {
        public static void main(String[] args) {
            try {
                ProcessRuntimeMode mode = ProcessRuntimeMode.valueOf(args[0]);
                String operation = args[1];
                boolean concurrentOwner = Boolean.parseBoolean(args[2]);
                ReentrantAction action = new ReentrantAction(operation);
                new ApplicationContextRunner()
                    .withConfiguration(AutoConfigurations.of(CompileFlowEnginePropertiesAutoConfiguration.class,
                            CompileFlowEngineAutoConfiguration.class))
                    .withPropertyValues("compileflow.engine.runtime-mode=" + mode)
                    .withBean("reentrantAction", ReentrantAction.class, () -> action)
                    .run(context -> {
                        try {
                            exercise(context, action, concurrentOwner);
                        } catch (Throwable failure) {
                            // Context close cannot rescue a regression that already deadlocked its owner.
                            failure.printStackTrace(System.out);
                            System.exit(2);
                        }
                    });
                System.out.println("CF_ENGINE_FACTORY_REENTRY_SUCCESS");
            } catch (Throwable failure) {
                failure.printStackTrace(System.out);
                System.exit(2);
            }
        }

        private static void exercise(ApplicationContext context, ReentrantAction action, boolean concurrentOwner)
                throws Exception {
            ProcessEngine engine = context.getBean(ProcessEngine.class);
            Object factory = context.getBean("&processEngine");
            action.context = context;
            FutureTask<ProcessResult<Map<String, Object>>> invocation =
                    new FutureTask<>(() -> engine.execute(definition(), Map.of()));
            Thread caller = start("reentrant-engine-caller", invocation);
            require(action.entered.await(10, TimeUnit.SECONDS), "Real action did not enter");
            FutureTask<Void> owner = null;
            if (concurrentOwner) {
                owner = new FutureTask<>(() -> {
                    ((SmartLifecycle) factory).stop();
                    return null;
                });
                Thread closer = start("external-engine-owner", owner);
                awaitOwnerDrain(closer);
                System.out.println("CF_ENGINE_FACTORY_OWNER_DRAINING=true");
            }
            action.invokeClose.countDown();
            Throwable rejected;
            try {
                rejected = action.rejection.get(2, TimeUnit.SECONDS);
            } catch (TimeoutException blocked) {
                System.out.println("CF_ENGINE_FACTORY_CALLBACK_STATE=" + caller.getState());
                for (StackTraceElement frame : caller.getStackTrace()) {
                    System.out.println("CF_ENGINE_FACTORY_CALLBACK_FRAME=" + frame);
                }
                throw new AssertionError("Callback waited for the owner before reaching the core close guard", blocked);
            }
            if (!concurrentOwner) {
                boolean stillOwned;
                try {
                    stillOwned = ((FactoryBean<?>) factory).getObject() == engine;
                } catch (Exception closedFactory) {
                    stillOwned = false;
                }
                System.out.println(
                        "CF_ENGINE_FACTORY_FIRST_REJECTION=" + (rejected == null
                        ? "none"
                        : rejected.getClass().getName()));
                System.out.println("CF_ENGINE_FACTORY_STILL_OWNED=" + stillOwned);
                require(stillOwned && ((SmartLifecycle) factory).isRunning(),
                        "Rejected callback consumed the Spring factory's engine ownership");
            }
            require(rejected instanceof IllegalStateException,
                    "An active engine action must receive the engine's close rejection");
            require(rejected.getMessage().contains("active operation or engine callback"),
                    "Callback did not reach the engine's thread eligibility boundary");
            action.exit.countDown();
            require(invocation.get(5, TimeUnit.SECONDS).isSuccess(), "Original invocation did not finish normally");
            if (owner == null) {
                ((SmartLifecycle) factory).stop();
            } else {
                owner.get(5, TimeUnit.SECONDS);
            }
            require(!((SmartLifecycle) factory).isRunning(), "External owner did not finish shutdown");
            try {
                engine.runtime().unload();
                throw new AssertionError("External owner lost the engine instead of closing it");
            } catch (IllegalStateException closed) {
                require(closed.getMessage().contains("closed"), "Unexpected admission rejection after shutdown");
            }
        }

        private static void awaitOwnerDrain(Thread owner) throws InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline) {
                boolean ownerClose = false;
                boolean waitingForCompletion = false;
                for (StackTraceElement frame : owner.getStackTrace()) {
                    ownerClose |= frame.getClassName().equals(DefaultProcessEngine.class.getName())
                            && frame.getMethodName().equals("closeAndAwaitTermination");
                    waitingForCompletion |= frame.getClassName().equals(FutureTask.class.getName())
                            && frame.getMethodName().equals("awaitDone");
                }
                if (ownerClose && waitingForCompletion) {
                    return;
                }
                Thread.sleep(1);
            }
            throw new AssertionError("External factory owner did not enter actual engine draining");
        }

        private static Thread start(String name, Runnable action) {
            Thread thread = new Thread(action, name);
            thread.setDaemon(true);
            thread.start();
            return thread;
        }

        private static void require(boolean condition, String message) {
            if (!condition) {
                throw new AssertionError(message);
            }
        }
    }

    public static final class ReentrantAction {
        private final String operation;
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch invokeClose = new CountDownLatch(1);
        private final CountDownLatch exit = new CountDownLatch(1);
        private final CompletableFuture<Throwable> rejection = new CompletableFuture<>();
        private volatile ApplicationContext context;

        private ReentrantAction(String operation) {
            this.operation = operation;
        }

        public String value() throws Exception {
            entered.countDown();
            ProbeMain.require(invokeClose.await(15, TimeUnit.SECONDS), "Callback entry was not released");
            Throwable failure = null;
            try {
                Object factory = context.getBean("&processEngine");
                if ("destroy".equals(operation)) {
                    ((DisposableBean) factory).destroy();
                } else {
                    ((SmartLifecycle) factory).stop();
                }
            } catch (Throwable rejected) {
                failure = rejected;
            }
            rejection.complete(failure);
            ProbeMain.require(exit.await(15, TimeUnit.SECONDS), "Callback exit was not released");
            return "ready";
        }
    }

    private static ProcessDefinition definition() {
        return ProcessDefinition.inline(ProcessModelType.TBBPM, "spring.factory.reentry",
                """
                <bpm code="spring.factory.reentry">
                    <var name="result" dataType="java.lang.String" inOutType="return"/>
                    <start id="start"><transition to="call"/></start>
                    <autoTask id="call">
                        <action type="bean" bean="reentrantAction" class="%s" method="value">
                            <output dataType="java.lang.String" target="result"/>
                        </action>
                        <transition to="end"/>
                    </autoTask>
                    <end id="end"/>
                </bpm>
                """
                    .formatted(ReentrantAction.class.getName()));
    }
}
