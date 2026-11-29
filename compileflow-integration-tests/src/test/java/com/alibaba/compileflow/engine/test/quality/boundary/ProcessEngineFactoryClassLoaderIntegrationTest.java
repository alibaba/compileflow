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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.semantic.ProcessCallInspector;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightOptions;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport;
import com.alibaba.compileflow.engine.test.support.helpers.ProcessEngineTestFactory;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Map;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ProcessEngineFactoryClassLoaderIntegrationTest {
    private static final String PROVIDER_RESOURCE =
            "META-INF/services/com.alibaba.compileflow.engine.bootstrap.ProcessEngineProvider";
    @TempDir
    Path temporaryDirectory;

    @Test
    void discoversTheEngineProviderFromTheConfiguredClassLoader() {
        Thread thread = Thread.currentThread();
        ClassLoader applicationClassLoader = getClass().getClassLoader();
        ClassLoader originalContextClassLoader = thread.getContextClassLoader();
        ClassLoader contextClassLoaderWithoutProviderMetadata = new ClassLoader(applicationClassLoader) {
            @Override
            public Enumeration<URL> getResources(String name) throws IOException {
                if (PROVIDER_RESOURCE.equals(name)) {
                    return Collections.emptyEnumeration();
                }
                return super.getResources(name);
            }
        };
        ProcessEngineConfig config = ProcessEngineTestFactory.builder().classLoader(applicationClassLoader).build();

        thread.setContextClassLoader(contextClassLoaderWithoutProviderMetadata);
        try (ProcessEngine engine = ProcessEngineFactory.create(config)) {
            assertThat(engine).isNotNull();
        } finally {
            thread.setContextClassLoader(originalContextClassLoader);
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void toolingUsesConfiguredLoaderAndRestoresCallerOnSuccessAndFailure(ProcessRuntimeMode mode) throws Exception {
        Path source = temporaryDirectory.resolve("CustomValue.java");
        Files.writeString(source, "package isolated; public final class CustomValue {}");
        Path classes = Files.createDirectory(temporaryDirectory.resolve("classes"));
        var compiler = ToolProvider.getSystemJavaCompiler();
        assertThat(compiler).isNotNull();
        assertThat(compiler.run(null, null, null, "-d", classes.toString(), source.toString())).isZero();

        Thread thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        ClassLoader callerLoader = ClassLoader.getPlatformClassLoader();
        try (var applicationLoader =
                new URLClassLoader(new URL[] {classes.toUri().toURL()}, getClass().getClassLoader())) {
            thread.setContextClassLoader(callerLoader);
            try (ProcessEngine engine = ProcessEngineFactory.create(ProcessEngineConfig
                .builder()
                .runtimeMode(mode)
                .classLoader(applicationLoader)
                .build())) {
                ProcessDefinition definition = typedDefinition("isolated.CustomValue");
                Object value = applicationLoader.loadClass("isolated.CustomValue").getConstructor().newInstance();
                assertThatThrownBy(() -> callerLoader.loadClass("isolated.CustomValue")).isInstanceOf(
                        ClassNotFoundException.class);
                assertThat(engine
                    .tooling()
                    .preflight(definition, ProcessPreflightOptions.strict())
                    .getOverallStatus())
                    .isEqualTo(ProcessPreflightReport.OverallStatus.PASS);
                assertThat(thread.getContextClassLoader()).isSameAs(callerLoader);
                assertThat(engine.execute(definition, Map.of("value", value)).isSuccess()).isTrue();
                assertThat(thread.getContextClassLoader()).isSameAs(callerLoader);
                assertThat(engine.tooling().generateJavaCode(definition)).contains("isolated.CustomValue");
                assertThat(thread.getContextClassLoader()).isSameAs(callerLoader);
                assertThat(((ProcessCallInspector) engine).inspectProcessCalls(definition)).isEmpty();
                assertThat(thread.getContextClassLoader()).isSameAs(callerLoader);

                ProcessDefinition invalid = typedDefinition("isolated.DoesNotExist");
                assertThatThrownBy(() -> engine.tooling().generateJavaCode(invalid))
                    .isInstanceOfSatisfying(CompileFlowException.class, failure -> assertThat(failure.getErrorCode())
                        .isEqualTo(ErrorCode.CF_VALIDATION_002));
                assertThat(thread.getContextClassLoader()).isSameAs(callerLoader);
                assertThatThrownBy(() -> ((ProcessCallInspector) engine).inspectProcessCalls(invalid))
                    .isInstanceOfSatisfying(CompileFlowException.class, failure -> assertThat(failure.getErrorCode())
                        .isEqualTo(ErrorCode.CF_VALIDATION_002));
                assertThat(thread.getContextClassLoader()).isSameAs(callerLoader);
            }
            assertThat(thread.getContextClassLoader()).isSameAs(callerLoader);
        } finally {
            thread.setContextClassLoader(original);
        }
    }

    private static ProcessDefinition typedDefinition(String type) {
        String code = "test.tooling.loader";
        return ProcessDefinition.inline(ProcessModelType.TBBPM, code,
                """
                <bpm code="%s">
                  <var name="value" dataType="%s" inOutType="param"/>
                  <start id="start"><transition to="end"/></start>
                  <end id="end"/>
                </bpm>
                """
                    .formatted(code, type));
    }
}
