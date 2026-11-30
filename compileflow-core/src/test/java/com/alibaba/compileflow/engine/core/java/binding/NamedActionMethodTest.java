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
package com.alibaba.compileflow.engine.core.java.binding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.core.java.compiler.GeneratedClassCompiler;
import com.alibaba.compileflow.engine.core.runtime.expression.RuntimeExpressionCompilerTest.Value$Type;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

public class NamedActionMethodTest {
    private static final ClassLoader LOADER = NamedActionMethodTest.class.getClassLoader();
    private static final String STRING = "java.lang.String";

    @Test
    void namedInputsReachTheirFormalParametersAndInheritedMethods() throws Exception {
        assertThat(call("send", List.of("body", "to"), List.of(STRING, STRING), List.of("\"text\"", "\"to\"")))
            .isEqualTo("to/text");
        assertThat(call("inherited", List.of("value"), List.of(STRING), List.of("\"inherited\""))).isEqualTo(
                "inherited");
    }

    @Test
    void directlyOrdersOnlyOrdinaryUniquePublicDeclarations() {
        assertThat(ActionMethodDeclaration.directParameterNames(Direct.class, "send")).containsExactly("to", "body");
        var binding = NamedActionMethod.resolve(Direct.class.getName(), "send", List.of("body", "to"),
                List.of(STRING, STRING), LOADER);
        assertThat(binding.call("receiver", List.of("body", "to"))).isEqualTo("receiver.send(to, body)");
        assertThat(ActionMethodDeclaration.directParameterNames(Handlers.class, "send")).isNull();
        assertThat(ActionMethodDeclaration.directParameterNames(Direct.class, "inherited")).isNull();
        assertThat(ActionMethodDeclaration.directParameterNames(Direct.class, "apply")).isNull();
        assertThat(ActionMethodDeclaration.directParameterNames(Direct.class, "echo")).isNull();
        assertThat(ActionMethodDeclaration.directParameterNames(Direct.class, "varargs")).isNull();
    }

    public static final class Direct extends Parent<String> implements java.util.function.Function<String, String> {
        public String send(String to, String body) {
            return to + body;
        }

        public String inherited(Integer other) {
            return other.toString();
        }

        public <T> T echo(T value) {
            return value;
        }

        public void varargs(String... values) {}

        @Override
        public String apply(String value) {
            return value;
        }
    }

    @Test
    void visibilityBridgesUseTheInheritedDeclarationButGenericOverridesExposeOnlyTheOverride() throws Exception {
        NamedActionMethod capacity =
                NamedActionMethod.resolve("java.lang.StringBuilder", "capacity", List.of(), List.of(), LOADER);
        assertThat(capacity.call("builder", List.of())).isEqualTo("builder.capacity()");
        assertThat(call("visible", List.of("businessName"), List.of(STRING), List.of("\"present\""))).isEqualTo(
                "present");
        assertThat(call("overridden", List.of("newName"), List.of(STRING), List.of("\"override\""))).isEqualTo(
                "override");
        assertThatThrownBy(() -> bind("overridden", List.of("oldName"), List.of(STRING))).hasMessageContaining(
                "newName");
    }

    @Test
    void targetFiltersOverloadsBeforeJavacAppliesConversionsOrInfersTypeVariables() throws Exception {
        assertThat(call("send", List.of("to"), List.of(STRING), List.of("\"to\""))).isEqualTo("object");
        assertThat(call("echo", List.of("to"), List.of(STRING), List.of("\"generic\""))).isEqualTo("generic");
        assertThat(call("inherited", List.of("value"), List.of(STRING), List.of("\"generic parent\"")))
            .isEqualTo("generic parent");
        assertThat(call("pick", List.of("value"), List.of(STRING), List.of("\"x\""))).isEqualTo("specific");
    }

    @Test
    void namedOverloadKeepsTheCovariantResultOfADiamondInterface() throws Exception {
        var binding =
                NamedActionMethod.resolve(Diamond.class.getName(), "select", List.of("to"), List.of(STRING), LOADER);
        String source = "package com.alibaba.compileflow.generated.binding; public class DiamondCall {"
                + "public static String call(" + Diamond.class.getCanonicalName() + " receiver) {" + "return "
                + binding.call("receiver", List.of("\"ok\"")) + "; } " + binding.declarations() + "}";
        java.lang.reflect.InvocationHandler handler =
                (ignored, method, args) -> method.getParameterTypes()[0] == Object.class ? args[0] : "wrong";
        Diamond proxy =
                (Diamond) java.lang.reflect.Proxy.newProxyInstance(LOADER, new Class<?>[] {Diamond.class}, handler);
        var caller = new GeneratedClassCompiler()
            .compile("com.alibaba.compileflow.generated.binding.DiamondCall", source, LOADER);
        assertThat(caller.getMethod("call", Diamond.class).invoke(null, proxy)).isEqualTo("ok");
    }

    @Test
    void inheritedGenericResultsKeepTheirMostSpecificTypeAfterErasure() throws Exception {
        var binding =
                NamedActionMethod.resolve(GenericDiamond.class.getName(), "select", List.of("to"), List.of(STRING),
                        LOADER);
        String source = "package com.alibaba.compileflow.generated.binding; public class ListCall {"
                + "public static String call(" + GenericDiamond.class.getCanonicalName() + " receiver) { return "
                + binding.call("receiver", List.of("\"ok\"")) + ".get(0); } " + binding.declarations() + "}";
        var caller =
                new GeneratedClassCompiler()
            .compile("com.alibaba.compileflow.generated.binding.ListCall", source, LOADER);
        java.lang.reflect.InvocationHandler handler = (ignored, method, arguments) -> List.of(arguments[0]);
        Object receiver =
                java.lang.reflect.Proxy.newProxyInstance(LOADER, new Class<?>[] {GenericDiamond.class}, handler);
        assertThat(caller.getMethod("call", GenericDiamond.class).invoke(null, receiver)).isEqualTo("ok");
    }

    @Test
    void genericParameterTypesAreCheckedWhenAnOverloadHasDifferentNames() {
        assertThatThrownBy(() -> call("list", List.of("to"), List.of("java.util.List<java.lang.Integer>"),
                List.of("java.util.List.of(1)")))
            .hasMessageContaining("compilation");
    }

    @Test
    void sameErasureAfterReorderingUsesGenericArgumentsOrReportsAmbiguity() throws Exception {
        List<String> names = List.of("items", "label");
        assertThat(
                call("collision", names, List.of("java.util.List<java.lang.Integer>", STRING),
                        List.of("java.util.List.of(1)", "\"label\"")))
            .isEqualTo("integers");
        assertThat(
                call("collision", names, List.of("java.util.List<java.lang.String>", STRING),
                        List.of("java.util.List.of(\"x\")", "\"label\"")))
            .isEqualTo("strings");
        assertThatThrownBy(() -> call("ambiguous", List.of("count", "label"), List.of("int", STRING),
                List.of("1", "\"x\"")))
            .hasMessageContaining("ambiguous");
    }

    @Test
    void namesCanSelectAcrossPermutationsAndVarargsRequireOneArray() throws Exception {
        assertThat(call("ordered", List.of("body", "to"), List.of(STRING, STRING), List.of("\"b\"", "\"t\""))).isEqualTo(
                "t/b");
        assertThat(call("join", List.of("values"), List.of(STRING + "[]"), List.of("new String[] {\"a\", \"b\"}")))
            .isEqualTo("ab");
        assertThatThrownBy(() -> call("join", List.of("values"), List.of(STRING), List.of("\"x\"")))
            .hasMessageContaining("java.lang.String[]");
        assertThatThrownBy(() -> bind("join", List.of(), List.of())).hasMessageContaining("values");
    }

    @Test
    void publicMethodCanInheritOrAcceptAnInaccessibleFormalType() throws Exception {
        String type = PublicValue.class.getCanonicalName();
        assertThat(call("hidden", List.of("input"), List.of(type), List.of("new " + type + "()"))).isEqualTo("visible");
    }

    @Test
    void generatedForwarderPreservesLiteralDollarSignsInJavaTypeNames() throws Exception {
        String type = Value$Type.class.getCanonicalName();
        assertThat(call("dollar", List.of("input"), List.of(type), List.of("new " + type + "(1)"))).isEqualTo("dollar");
    }

    @Test
    void duplicateUnknownAndMissingNamesFailWithMethodAndExpectedNames() {
        assertThatThrownBy(() -> bind("send", List.of("to", "to"), List.of(STRING, STRING)))
            .hasMessageContaining("Duplicate")
            .hasMessageContaining("to")
            .hasMessageContaining("send");
        assertThatThrownBy(() -> bind("send", List.of("to", "boddy"), List.of(STRING, STRING)))
            .hasMessageContaining("boddy")
            .hasMessageContaining("body")
            .hasMessageContaining("send");
        assertThatThrownBy(() -> bind("ordered", List.of("to"), List.of(STRING)))
            .hasMessageContaining("to")
            .hasMessageContaining("body");
    }

    @Test
    void unavailableParameterMetadataNeverFallsBackToArgumentPosition() {
        String type = "com.alibaba.compileflow.generated.binding.NoNames";
        Class<?> noNames = new GeneratedClassCompiler()
            .compile(type,
                    "package com.alibaba.compileflow.generated.binding;" + "public class NoNames { public void send(String to) {} }",
                    LOADER);
        assertThatThrownBy(() -> NamedActionMethod.resolve(type, "send", List.of("arg0"), List.of(STRING),
                noNames.getClassLoader()))
            .hasMessageContaining("-parameters")
            .hasMessageContaining("send");
    }

    private static NamedActionMethod bind(String method, List<String> targets, List<String> types) {
        return NamedActionMethod.resolve(Handlers.class.getName(), method, targets, types, LOADER);
    }

    private static String call(String method, List<String> targets, List<String> types, List<String> values)
            throws ReflectiveOperationException {
        NamedActionMethod binding = bind(method, targets, types);
        StringBuilder code = new StringBuilder(
                "package com.alibaba.compileflow.generated.binding;\n"
                + binding.imports("com.alibaba.compileflow.generated.binding.TestNamedCall")
                + "public class TestNamedCall { public static String run() throws Exception {\n");
        List<String> variables = new ArrayList<>();
        for (int index = 0; index < types.size(); index++) {
            String name = "a" + index;
            variables.add(name);
            code.append(types.get(index)).append(' ').append(name).append(" = ").append(values.get(index)).append(";\n");
        }
        code
            .append("return ")
            .append(binding.call("new " + Handlers.class.getCanonicalName() + "()", variables))
            .append(";\n}\n")
            .append(binding.declarations())
            .append("}");
        return (String) new GeneratedClassCompiler()
            .compile("com.alibaba.compileflow.generated.binding.TestNamedCall", code.toString(), LOADER)
            .getMethod("run")
            .invoke(null);
    }

    public interface WideResult {
        CharSequence select(Object to);
    }

    public interface NarrowResult {
        String select(Object to);
    }

    public interface Diamond extends WideResult, NarrowResult {
        String select(String other);
    }

    public interface WideList {
        List<? extends CharSequence> select(Object to);
    }

    public interface NarrowList {
        List<String> select(Object to);
    }

    public interface GenericDiamond extends NarrowList, WideList {
        List<String> select(String other);
    }

    static class Hidden {
    }

    public static final class PublicValue extends Hidden {
    }

    static class HiddenParent<T> {
        public String visible(String businessName) {
            return businessName;
        }

        public T overridden(T oldName) {
            return oldName;
        }
    }

    public static class Parent<T> extends HiddenParent<String> {
        @Override
        public String overridden(String newName) {
            return newName;
        }

        public T inherited(T value) {
            return value;
        }
    }

    public static final class Handlers extends Parent<String> {
        public String send(String to, String body) {
            return to + "/" + body;
        }

        public String send(Object to) {
            return "object";
        }

        public String send(String recipient) {
            return "string";
        }

        public <T extends CharSequence> T echo(T to) {
            return to;
        }

        public String echo(String recipient) {
            return "wrong";
        }

        public String inherited(Integer other) {
            return "wrong";
        }

        public String pick(Object value) {
            return "object";
        }

        public String pick(CharSequence value) {
            return "specific";
        }

        public String list(List<String> to) {
            return "list";
        }

        public String list(Object other) {
            return "wrong";
        }

        public String collision(List<Integer> items, String label) {
            return "integers";
        }

        public String collision(String label, List<String> items) {
            return "strings";
        }

        public String ambiguous(int count, String label) {
            return "first";
        }

        public String ambiguous(String label, int count) {
            return "second";
        }

        public String ordered(CharSequence to, String body) {
            return to + "/" + body;
        }

        public String ordered(Integer body, Object to) {
            return "integer";
        }

        public String join(String... values) {
            return String.join("", values);
        }

        public String hidden(Hidden input) {
            return "visible";
        }

        public String hidden(Integer other) {
            return "other";
        }

        public String dollar(Value$Type input) {
            return "dollar";
        }

        public String dollar(Object other) {
            return "other";
        }
    }
}
