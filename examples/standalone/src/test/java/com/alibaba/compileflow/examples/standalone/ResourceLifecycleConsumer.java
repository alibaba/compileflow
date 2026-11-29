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

import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.core.assembly.EngineAssembly;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import com.alibaba.compileflow.engine.core.assembly.EngineDependencies;
import com.alibaba.compileflow.engine.spi.event.ProcessEventListener;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessObservabilityConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightOptions;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import java.io.IOException;
import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** Packaged test probe for real worker termination, generated loaders, and borrowed resource ownership. */
public final class ResourceLifecycleConsumer {
    private static final ProcessDefinition FLOW = ProcessDefinition.classpath(ProcessModelType.TBBPM,
            "standalone.resources", "flows/resources.bpm");
    private static final Pattern ENGINE_THREAD = Pattern.compile("^(compileflow-engine-[0-9]+-).+$");
    private static final Set<String> FAMILIES = Set.of("runtime-load", "preflight", "action-timeout",
            "parallel", "parallel-coordinator", "event-delivery");

    private ResourceLifecycleConsumer() {}

    public static void main(String[] args) throws Exception {
        require(args.length == 0, "No arguments are expected");
        Path probeJar = jarOf(ResourceLifecycleConsumer.class);
        require(probeJar.equals(jarOf(ResourceProbe.class)) && probeJar.equals(jarOf(ResourceActions.class)),
                "Probe classes must share the packaged test JAR");
        require(!probeJar.equals(jarOf(ProcessEngine.class)), "API must come from its independent SDK JAR");
        System.out.println("CF_STANDALONE_PROBE=" + probeJar.toUri());
        System.out.println("CF_STANDALONE_PROBE_API=" + jarOf(ProcessEngine.class).toUri());
        for (ProcessRuntimeMode mode : ProcessRuntimeMode.values()) {
            run(mode);
        }
        System.out.println("CF_STANDALONE_PROBE_SUCCESS cases=2 actions=4");
    }

    private static void run(ProcessRuntimeMode mode) throws Exception {
        BorrowedLoader applicationLoader = new BorrowedLoader(ResourceLifecycleConsumer.class.getClassLoader());
        ResourceActions actions = new ResourceActions(applicationLoader);
        ExecutorService caller = Executors.newSingleThreadExecutor(task -> new Thread(task, "standalone-consumer-caller"));
        ProcessEngineConfig config = ProcessEngineConfig.builder().runtimeMode(mode)
                .classLoader(applicationLoader)
                .observability(ProcessObservabilityConfig.builder().eventsAsync(true).build())
                .shutdownTimeout(Duration.ofSeconds(15)).build();
        EngineDependencies dependencies = EngineAssembly.assemble(config, new LocalRoutingState(), null,
                new ProbeComponentResolver(actions));
        ProcessEngine engine = EngineAssembly.create(config, dependencies);
        ResourceProbe probe = dependencies.extensions().getExtensions(ProcessEventListener.EXT_CODE,
                ProcessEventListener.class).stream().filter(ResourceProbe.class::isInstance)
                .map(ResourceProbe.class::cast).findFirst().orElseThrow();
        try {
            System.out.println("CF_STANDALONE_PROBE_ENGINE=" + jarOf(engine.getClass()).toUri());
            require(engine.tooling().preflight(FLOW, ProcessPreflightOptions.strict()).getOverallStatus()
                    == ProcessPreflightReport.OverallStatus.PASS, "Resource preflight failed");
            engine.runtime().warmUp(FLOW);
            require(actions.actions.get() == 0, "Preparation executed an action");
            var execution = caller.submit(() -> engine.execute(FLOW, Map.of()));
            ResourceProbe.await(actions.actionsEntered, "both real action workers");
            ResourceProbe.await(probe.eventEntered, "real asynchronous listener");
            String prefix = enginePrefix(actions.actionThreads.values().iterator().next().getName());
            Map<Long, Thread> owned = capture(prefix);
            owned.putAll(actions.actionThreads);
            for (String family : FAMILIES) {
                require(owned.values().stream().anyMatch(thread -> family(thread.getName(), prefix).equals(family)),
                        "Engine resource family was not actually exercised: " + family);
            }
            require(owned.values().stream().allMatch(Thread::isAlive), "A recorded worker did not enter the held window");
            List<WeakReference<ClassLoader>> loaders = actions.generatedLoaders();
            if (mode == ProcessRuntimeMode.COMPILED) require(!loaders.isEmpty(), "Generated runtime loader was not observed");
            require(loaders.stream().allMatch(reference -> reference.get() != null), "Runtime loader was not retained before close");
            actions.releaseActions.countDown();
            var result = execution.get(15, TimeUnit.SECONDS);
            require(result.isSuccess() && Map.of("timedResult", 7, "parallelResult", 11).equals(result.getOutput()),
                    "Resource flow failed or returned incorrect outputs");
            require(actions.actions.get() == 2, "Resource flow action count differs");

            Future<?> closing = caller.submit(engine::close);
            Thread cleanup = awaitCleanup(prefix, closing);
            owned.put(cleanup.getId(), cleanup);
            require(!closing.isDone(), "Close completed while the original listener still owned a worker");
            probe.releaseEvent.countDown();
            closing.get(15, TimeUnit.SECONDS);
            awaitExit(owned.values());
            require(capture(prefix).isEmpty(), "Engine still owns a live thread after shutdown");
            for (Thread thread : owned.values()) {
                require(!thread.isAlive(), "Original engine thread is still alive");
                System.out.println("CF_STANDALONE_THREAD " + mode + " id=" + thread.getId() + " name=" + thread.getName()
                        + " aliveBefore=true aliveAfter=false");
            }

            int ownedCount = owned.size();
            // Thread references are retained until their actual exit has been proved. Drop the
            // observer's references now: terminated threads can themselves retain an inherited
            // context loader, which would otherwise make this oracle pin the resource it measures.
            owned.clear(); actions.actionThreads.clear(); cleanup = null;
            int reclaimed = awaitReclaimed(actions, loaders.size());
            // Keep the closed engine strongly reachable: collection must follow its close path,
            // not merely disappearance of the whole engine instance at JVM exit.
            Reference.reachabilityFence(engine);
            require(probe.closeCalls.get() == 1, "Engine did not close its declared extension exactly once");
            require(!actions.isClosed() && !applicationLoader.closed && actions.hostRead() == 42,
                    "Engine closed an application-owned dependency");
            require(applicationLoader.getResource("flows/resources.bpm") != null, "Borrowed class loader is unusable");
            require(caller.submit(() -> 42).get(5, TimeUnit.SECONDS) == 42, "Engine closed the application executor");
            System.out.println("CF_STANDALONE_RESOURCE " + mode + " ownedThreads=" + ownedCount + " families=6"
                    + " generatedLoaders=" + loaders.size() + " reclaimedLoaders=" + reclaimed
                    + " borrowedUsable=true cleanupBlocked=true ownedExtensionClosed=true actions=2");
        } finally {
            actions.releaseActions.countDown(); probe.releaseEvent.countDown();
            try { engine.close(); }
            finally {
                actions.close(); applicationLoader.close(); caller.shutdown();
                require(caller.awaitTermination(15, TimeUnit.SECONDS), "Application executor did not terminate");
            }
        }
    }

    private static Path jarOf(Class<?> type) throws Exception {
        Path path = Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toRealPath();
        require(Files.isRegularFile(path) && path.getFileName().toString().endsWith(".jar"),
                "Expected packaged JAR for " + type.getName());
        return path;
    }

    private static final class ProbeComponentResolver implements ProcessComponentResolver {
        private final ResourceActions actions;

        private ProbeComponentResolver(ResourceActions actions) {
            this.actions = actions;
        }

        @Override
        public <T> T resolve(String name, Class<T> type) {
            require("resources".equals(name) && type == ResourceActions.class, "Unexpected resource component");
            return type.cast(actions);
        }
    }

    private static String enginePrefix(String name) {
        var matcher = ENGINE_THREAD.matcher(name);
        require(matcher.matches(), "Action did not run on its own engine worker");
        return matcher.group(1);
    }
    private static String family(String name, String prefix) {
        String tail = name.substring(prefix.length());
        if (tail.equals("cleanup")) return tail;
        int sequence = tail.lastIndexOf('-');
        return sequence < 0 ? tail : tail.substring(0, sequence);
    }
    private static Map<Long, Thread> capture(String prefix) {
        Map<Long, Thread> result = new LinkedHashMap<>();
        for (Thread thread : Thread.getAllStackTraces().keySet())
            if (thread.isAlive() && thread.getName().startsWith(prefix)) result.put(thread.getId(), thread);
        return result;
    }
    private static Thread awaitCleanup(String prefix, Future<?> closing) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            for (Thread thread : capture(prefix).values())
                if (thread.getName().equals(prefix + "cleanup")) return thread;
            require(!closing.isDone(), "Close completed without draining the held listener");
            Thread.sleep(10);
        }
        throw new AssertionError("Actual cleanup thread did not enter");
    }
    private static void awaitExit(Iterable<Thread> threads) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        for (Thread thread : threads) {
            while (thread.isAlive() && System.nanoTime() < deadline) thread.join(20);
            require(!thread.isAlive(), "Original engine thread did not terminate: " + thread.getName());
        }
    }
    private static int awaitReclaimed(ResourceActions actions, int expected) throws InterruptedException {
        int observed = 0;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (observed < expected && System.nanoTime() < deadline) {
            System.gc();
            while (actions.reclaimedLoaders.poll() != null) observed++;
            if (observed < expected) Thread.sleep(20);
        }
        require(observed == expected, "Closed engine still retains generated runtime loader(s), or GC was unavailable");
        return observed;
    }
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
    private static final class BorrowedLoader extends URLClassLoader {
        boolean closed;
        BorrowedLoader(ClassLoader parent) { super(new URL[0], parent); }
        @Override public void close() throws IOException { closed = true; super.close(); }
    }
}