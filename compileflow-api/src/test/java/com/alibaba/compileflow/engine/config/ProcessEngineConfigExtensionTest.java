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
package com.alibaba.compileflow.engine.config;

import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.common.extension.Extension;
import java.io.IOException;
import java.net.URL;
import java.util.Enumeration;
import org.junit.jupiter.api.Test;

class ProcessEngineConfigExtensionTest {
    @Test
    void configurationDoesNotDiscoverOrConstructProviders() {
        ClassLoader loader = new ClassLoader(getClass().getClassLoader()) {
            @Override
            public Enumeration<URL> getResources(String name) throws IOException {
                if (name.equals("META-INF/services/" + Extension.class.getName())) {
                    throw new AssertionError("configuration must not discover extensions");
                }
                return super.getResources(name);
            }
        };
        ProcessEngineConfig config = ProcessEngineConfig.builder().classLoader(loader).build();
        assertThat(config.getClassLoader()).isSameAs(loader);
    }
}
