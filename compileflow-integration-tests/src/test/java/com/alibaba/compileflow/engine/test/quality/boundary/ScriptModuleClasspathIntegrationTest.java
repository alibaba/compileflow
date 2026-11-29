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
package com.alibaba.compileflow.engine.test.quality.boundary;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class ScriptModuleClasspathIntegrationTest {
    private static final String MODULE_CLASS = "com.alibaba.compileflow.script.qlexpress.QlExpressScriptExecutor";
    private static final String LIBRARY = "com.alibaba.qlexpress4.Express4Runner";

    @Test
    void javaFlowsAndScriptsExecuteWithNeitherQlModuleNorLibraryOnTheClasspath() throws Exception {
        Set<Path> excluded = Set.of(location(MODULE_CLASS), location(LIBRARY));
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        List<URL> urls = new ArrayList<>();
        for (String entry : classpath.split(Pattern.quote(File.pathSeparator))) {
            Path path = Path.of(entry).toRealPath();
            if (!excluded.contains(path)) {
                urls.add(path.toUri().toURL());
            }
        }
        try (URLClassLoader loader = new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader())) {
            assertThatThrownBy(() -> Class.forName(MODULE_CLASS, false, loader)).isInstanceOf(
                    ClassNotFoundException.class);
            assertThatThrownBy(() -> Class.forName(LIBRARY, false, loader)).isInstanceOf(ClassNotFoundException.class);
            Thread thread = Thread.currentThread();
            ClassLoader original = thread.getContextClassLoader();
            thread.setContextClassLoader(loader);
            try {
                Class<?> probe = Class.forName(Probe.class.getName(), true, loader);
                if (probe.getClassLoader() != loader) {
                    throw new AssertionError("Probe escaped the isolated runtime classpath");
                }
                probe.getMethod("run", boolean.class).invoke(null, false);
            } catch (InvocationTargetException failure) {
                if (failure.getCause() instanceof Exception exception) {
                    throw exception;
                }
                if (failure.getCause() instanceof Error error) {
                    throw error;
                }
                throw failure;
            } finally {
                thread.setContextClassLoader(original);
            }
        }
    }

    @Test
    void moduleOnTheClasspathEnablesQlThroughItsServiceDeclaration() throws Exception {
        Class.forName(MODULE_CLASS);
        Class.forName(LIBRARY);
        Probe.run(true);
    }

    private static Path location(String className) throws Exception {
        return Path
            .of(Class.forName(className).getProtectionDomain().getCodeSource().getLocation().toURI())
            .toRealPath();
    }

    public static final class Probe {
        private static final String JAVA_FLOW =
                """
                <bpm code="test.without-ql">
                  <var name="value" dataType="java.lang.String" inOutType="param"/>
                  <var name="actionResult" dataType="java.lang.String" inOutType="return"/>
                  <var name="result" dataType="java.lang.String" inOutType="return"/>
                  <start id="start"><transition to="action"/></start>
                  <autoTask id="action">
                    <action type="class" class="com.alibaba.compileflow.engine.test.support.mocks.MockJavaService" method="processString">
                      <input target="input" dataType="java.lang.String" source="value"/>
                      <output dataType="java.lang.String" target="actionResult"/>
                    </action>
                    <transition to="script"/>
                  </autoTask>
                  <scriptTask id="script">
                    <action type="script" language="java">
                      <input target="value" dataType="java.lang.String" source="actionResult"/>
                      <output dataType="java.lang.String" target="result"/>
                      <code>return value + "-script";</code>
                    </action>
                    <transition to="end"/>
                  </scriptTask>
                  <end id="end"/>
                </bpm>
                """;
        private static final String QL_FLOW =
                """
                <bpm code="test.missing-language-module">
                  <var name="result" dataType="java.lang.Integer" inOutType="return"/>
                  <start id="start"><transition to="script"/></start>
                  <scriptTask id="script">
                    <action type="script" language="qlexpress">
                      <output target="result" dataType="java.lang.Integer"/>
                      <code>1 + 1</code>
                    </action>
                    <transition to="end"/>
                  </scriptTask>
                  <end id="end"/>
                </bpm>
                """;

        public static void run(boolean qlAvailable) {
            for (ProcessRuntimeMode mode : ProcessRuntimeMode.values()) {
                ProcessEngineConfig config =
                        ProcessEngineConfig
                    .builder()
                    .runtimeMode(mode)
                    .classLoader(Probe.class.getClassLoader())
                    .build();
                try (ProcessEngine engine = ProcessEngineFactory.create(config)) {
                    var result = engine.execute(ProcessDefinition.inline(ProcessModelType.TBBPM, "test.without-ql",
                                    JAVA_FLOW), Map.of("value", "java"));
                    if (!result.isSuccess()
                            || !Map
                        .of("actionResult", "processed_java", "result", "processed_java-script")
                        .equals(result.getOutput())) {
                        throw new AssertionError(
                                "Java execution failed without QL in " + mode + ": " + result.getError());
                    }
                    if (qlAvailable) {
                        var qlResult = engine
                            .execute(ProcessDefinition.inline(ProcessModelType.TBBPM, "test.missing-language-module",
                                            QL_FLOW), Map.of())
                            .orElseThrow();
                        if (!Map.of("result", 2).equals(qlResult)) {
                            throw new AssertionError("Discovered QL execution failed in " + mode + ": " + qlResult);
                        }
                        continue;
                    }
                    try {
                        engine
                            .tooling()
                            .generateJavaCode(ProcessDefinition.inline(ProcessModelType.TBBPM,
                                    "test.missing-language-module", QL_FLOW));
                        throw new AssertionError("Missing module silently supplied a QL language");
                    } catch (CompileFlowException.ConfigurationException expected) {
                        if (!expected
                            .getMessage()
                            .contains("No script executor is registered for language 'qlexpress'")) {
                            throw expected;
                        }
                    }
                }
            }
        }
    }
}
