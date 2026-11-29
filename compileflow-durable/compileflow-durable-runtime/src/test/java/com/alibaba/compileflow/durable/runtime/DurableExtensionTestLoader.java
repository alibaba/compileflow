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
package com.alibaba.compileflow.durable.runtime;

import com.alibaba.compileflow.common.extension.Extension;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.stream.Collectors;

/**
 * Builds standard service declarations for isolated test extensions.
 */
final class DurableExtensionTestLoader {
    private DurableExtensionTestLoader() {
    }

    static URLClassLoader create(Path directory, Class<?>... implementations) throws IOException {
        Path service = directory.resolve("META-INF/services/" + Extension.class.getName());
        Files.createDirectories(service.getParent());
        Files.writeString(service,
                Arrays.stream(implementations).map(Class::getName).collect(Collectors.joining("\n", "", "\n")));
        return new URLClassLoader(new URL[] {directory.toUri().toURL()},
                DurableExtensionTestLoader.class.getClassLoader());
    }
}
