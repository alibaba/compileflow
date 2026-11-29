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
package com.alibaba.compileflow.engine.core.java.expression;

import java.util.Objects;

/**
 * Preserves user expression source while isolating generated syntax from its comments.
 *
 * @author yusu
 */
public final class JavaExpressionSource {
    private JavaExpressionSource() {
    }

    /**
     * Parenthesizes source without rewriting literals, comments, or text blocks.
     *
     * @param source exact expression source
     * @return expression with line boundaries before generated closing syntax
     */
    public static String parenthesized(String source) {
        return "(\n" + Objects.requireNonNull(source, "source") + "\n)";
    }
}
