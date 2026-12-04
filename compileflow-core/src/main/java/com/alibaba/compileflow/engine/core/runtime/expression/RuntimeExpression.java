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
package com.alibaba.compileflow.engine.core.runtime.expression;

import static com.alibaba.compileflow.engine.core.semantic.rules.SemanticText.requireExpression;
import static com.alibaba.compileflow.engine.core.semantic.rules.SemanticText.requireIdentity;
import com.alibaba.compileflow.engine.core.java.expression.JavaExpressionInspector;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * One exact Java expression and its source-neutral lexical binding contract.
 * A non-null declared source type requests an explicit declared-value mapping into the result type.
 * Otherwise javac checks the expression directly against the result type.
 *
 * @author yusu
 */
public record RuntimeExpression(String source, Kind kind, List<Binding> bindings, String resultType,
        String declaredSourceType) {
    public RuntimeExpression(String source, Kind kind, List<Binding> bindings) {
        this(source, kind, bindings, kind == Kind.CONDITION ? "java.lang.Boolean" : "java.lang.Object", null);
    }

    public RuntimeExpression(String source, Kind kind, List<Binding> bindings, String resultType) {
        this(source, kind, bindings, resultType, null);
    }

    /**
     * Binds an authored Java expression to its exact visible types without value coercion.
     */
    public static RuntimeExpression bind(String source, Kind kind,
            Map<String, ProcessSemanticPlan.VisibleVariable> visibleVariables, String resultType) {
        Set<String> referenced = JavaExpressionInspector.referencedIdentifiers(source, visibleVariables.keySet());
        List<Binding> bindings = visibleVariables
            .values()
            .stream()
            .filter(variable -> referenced.contains(variable.name()))
            .map(variable -> new Binding(variable.name(), variable.typeName(),
                    variable.origin() == ProcessSemanticPlan.VisibleVariable.Origin.PROCESS ? Origin.PROCESS : Origin.LEXICAL))
            .toList();
        return new RuntimeExpression(source, kind, bindings, resultType);
    }

    public RuntimeExpression {
        source = requireExpression(source, "source");
        kind = Objects.requireNonNull(kind, "kind");
        resultType = requireIdentity(resultType, "resultType");
        if (declaredSourceType != null) {
            declaredSourceType = requireIdentity(declaredSourceType, "declaredSourceType");
            if (kind != Kind.VALUE) {
                throw new IllegalArgumentException("Declared source conversions require a value expression");
            }
        }
        if (kind == Kind.CONDITION && !resultType.equals("java.lang.Boolean")) {
            throw new IllegalArgumentException("Condition result type must be java.lang.Boolean");
        }
        bindings = List.copyOf(Objects.requireNonNull(bindings, "bindings"));
        Set<String> names = new HashSet<>();
        for (Binding binding : bindings) {
            Binding value = Objects.requireNonNull(binding, "binding");
            if (!names.add(value.name())) {
                throw new IllegalArgumentException("Duplicate expression binding '" + value.name() + "'");
            }
        }
    }

    public enum Kind {
        VALUE,
        CONDITION
    }

    public record Binding(String name, String typeName, Origin origin) {
        public Binding(String name, String typeName) {
            this(name, typeName, Origin.PROCESS);
        }

        public Binding {
            name = requireIdentity(name, "name");
            typeName = requireIdentity(typeName, "typeName");
            origin = Objects.requireNonNull(origin, "origin");
        }
    }

    public enum Origin {
        PROCESS,
        LEXICAL
    }
}
