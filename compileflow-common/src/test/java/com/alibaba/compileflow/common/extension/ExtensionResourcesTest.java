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
package com.alibaba.compileflow.common.extension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.junit.jupiter.api.Test;

public class ExtensionResourcesTest {
    @Test
    void bindingsUseExactTypesAndKeepBorrowedIdentity() {
        StringBuilder value = new StringBuilder("application-owned");
        ExtensionResources resources = ExtensionResources.builder().bind(CharSequence.class, value).build();
        assertThat(resources.require(CharSequence.class)).isSameAs(value);
        assertThat(resources.find(StringBuilder.class)).isEmpty();
        assertThat(resources.find(Object.class)).isEmpty();
        assertThatThrownBy(() -> resources.require(StringBuilder.class))
            .isInstanceOf(ExtensionException.class)
            .hasMessageContaining(StringBuilder.class.getName());
    }

    @Test
    void laterBuilderChangesDoNotChangeExistingEngines() {
        var builder = ExtensionResources.builder();
        ExtensionResources empty = builder.build();
        ExtensionResources first = builder.bind(String.class, "first").build();
        ExtensionResources second = builder.bind(Integer.class, 2).build();
        assertThat(empty.find(String.class)).isEmpty();
        assertThat(first.find(Integer.class)).isEmpty();
        assertThat(second.require(Integer.class)).isEqualTo(2);
        assertThatThrownBy(() -> builder.bind(String.class, "replacement"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Duplicate");
        assertThat(builder.build().require(String.class)).isEqualTo("first");
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void invalidKeysValuesAndHiddenExtensionInstancesCannotEnterTheEnvironment() {
        assertThatThrownBy(() -> ExtensionResources.builder().bind(null, "value")).isInstanceOf(
                NullPointerException.class);
        assertThatThrownBy(() -> ExtensionResources.builder().bind(String.class, null))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> ExtensionResources.empty().find(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> ExtensionResources.builder().bind((Class) String.class, 1))
            .isInstanceOf(ClassCastException.class);
        Extension<?> extension = new Extension<ExtensionContext>() {
        };
        assertThatThrownBy(() -> ExtensionResources.builder().bind(Object.class, extension))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("must be discovered");
    }
}
