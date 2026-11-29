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

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares an extension created by the framework through its public no-argument constructor.
 * Implementations are listed under {@code META-INF/services/} for {@link Extension}.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface ExtensionRealization {
    /**
     * Higher numbers run first. Explicit ordered traversal breaks ties by implementation binary name.
     * Fixed single and named selection reject ties at the highest priority.
     * Built-in defaults use {@link Integer#MIN_VALUE}.
     * @return selection and invocation priority
     */
    int priority() default 500;
}
