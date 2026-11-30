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

import com.alibaba.compileflow.common.codec.Sha256;
import com.alibaba.compileflow.engine.core.type.DataTypes;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.apache.commons.lang3.ClassUtils;

/**
 * Binds XML targets to the public parameter names on the declared Java receiver. Input expressions
 * have already been evaluated in XML order when their local variables reach this binding.
 * Java itself checks invocation conversions, type inference and most-specific overload selection.
 */
public final class NamedActionMethod {
    private final String methodName;
    private final List<Integer> inputOrder;
    private final String bridgeName;
    private final String declarations;
    private final List<String> importedOwners;
    private final boolean observed;

    private NamedActionMethod(String methodName, List<Integer> inputOrder, String bridgeName, String declarations,
            List<String> importedOwners, boolean observed) {
        this.observed = observed;
        this.methodName = methodName;
        this.inputOrder = inputOrder;
        this.bridgeName = bridgeName;
        this.declarations = declarations;
        this.importedOwners = List.copyOf(importedOwners);
    }

    /**
     * Resolves the named argument contract without initializing or obtaining an application object.
     *
     * @param declaredClass declared receiver class or interface
     * @param method public Java method name
     * @param targets XML input targets in declaration order
     * @param declaredTypes Java model types of the inputs in the same order
     * @param loader application class loader supplying the contract
     * @return Java source binding for the named invocation
     */
    public static NamedActionMethod resolve(String declaredClass, String method, List<String> targets,
            List<String> declaredTypes, ClassLoader loader) {
        return resolve(declaredClass, method, targets, declaredTypes, null, loader);
    }

    /**
     * Resolves a call whose generated forwarder may need a publicly nameable result type.
     *
     * @param declaredClass declared receiver class or interface
     * @param method public Java method name
     * @param targets XML input targets in declaration order
     * @param declaredTypes Java model types of the inputs in the same order
     * @param resultType expected Java result type, or null to capture an arbitrary result
     * @param loader application class loader supplying the contract
     * @return Java source binding for the named invocation
     */
    public static NamedActionMethod resolve(String declaredClass, String method, List<String> targets,
            List<String> declaredTypes, String resultType, ClassLoader loader) {
        return resolve(declaredClass, method, targets, declaredTypes, resultType, loader, false);
    }

    public static NamedActionMethod resolve(String declaredClass, String method, List<String> targets,
            List<String> declaredTypes, String resultType, ClassLoader loader, boolean observed) {
        String location = declaredClass + "." + method;
        if (targets.size() != declaredTypes.size()) {
            throw new IllegalArgumentException("Mismatched input targets and types for " + location);
        }
        Map<String, Integer> indices = new LinkedHashMap<>();
        for (int index = 0; index < targets.size(); index++) {
            String target = targets.get(index);
            if (indices.putIfAbsent(target, index) != null) {
                throw new IllegalArgumentException("Duplicate input target '" + target + "' for " + location);
            }
        }
        Class<?> receiver = DataTypes.getJavaClass(declaredClass, loader);
        List<String> simpleNames = ActionMethodDeclaration.directParameterNames(receiver, method);
        if (!observed && simpleNames != null) {
            List<Integer> directOrder = inputOrder(simpleNames, indices);
            if (directOrder != null) {
                return new NamedActionMethod(method, directOrder, null, "", List.of(), false);
            }
        }
        List<ActionMethodDeclaration> methods = ActionMethodDeclaration.find(receiver, method);
        List<Candidate> candidates = new ArrayList<>();
        boolean needsBridge = false;
        boolean unavailableNames = false;
        for (ActionMethodDeclaration candidate : methods) {
            if (candidate.parameters().size() != targets.size()) {
                // An expanded varargs call must not win over a fixed-arity named signature.
                needsBridge |= candidate.varargs() && candidate.parameters().size() - 1 <= targets.size();
                continue;
            }
            if (!candidate.namesPresent()) {
                unavailableNames = true;
                needsBridge = true;
                continue;
            }
            List<Integer> order = inputOrder(candidate.names(), indices);
            if (order == null) {
                needsBridge = true;
                continue;
            }
            // A named vararg is one array. A forwarding signature prevents javac from expanding it.
            needsBridge |= candidate.varargs();
            candidates.add(new Candidate(candidate, order));
        }
        if (candidates.isEmpty()) {
            List<String> signatures = methods.stream().map(ActionMethodDeclaration::signature).toList();
            throw new IllegalArgumentException(
                    "Cannot bind input targets " + targets + " to " + location + ". Expected public parameter names "
                    + signatures
                    + (unavailableNames ? ". Compile the declared business class or interface with -parameters" : ""));
        }
        List<Integer> order = candidates.get(0).order();
        boolean sameOrder = candidates
            .stream()
            .allMatch(candidate -> order.equals(candidate.order()));
        boolean opaqueSignature =
                observed && candidates.stream().anyMatch(candidate -> !candidate.method().signatureVisible());
        if ((!observed || opaqueSignature) && sameOrder && !needsBridge) {
            return new NamedActionMethod(method, order, null, "", List.of(), observed);
        }
        List<Class<?>> inputTypes =
                declaredTypes
            .stream()
            .<Class<?>>map(type -> DataTypes.getJavaClass(type, loader))
            .toList();
        if ((!observed || opaqueSignature) && sameOrder
                && candidates.stream().noneMatch(candidate -> candidate.method().varargs())) {
            // Keep a direct call if Java could not apply any excluded overload in this layout.
            // This also allows ordinary calls to inherited signatures containing non-public types.
            Class<?>[] positional = order.stream().map(inputTypes::get).toArray(Class<?>[]::new);
            Set<ActionMethodDeclaration> eligible =
                    candidates.stream().map(Candidate::method).collect(Collectors.toSet());
            if (methods
                .stream()
                .filter(candidate -> !eligible.contains(candidate))
                .noneMatch(candidate -> candidate.varargs()
                        || candidate.erasedParameters().size() == positional.length
                        && ClassUtils.isAssignable(positional, rawTypes(candidate.erasedParameters(), loader)))) {
                return new NamedActionMethod(method, order, null, "", List.of(), observed);
            }
        }
        candidates.removeIf(candidate -> !ClassUtils.isAssignable(inputTypes.toArray(Class<?>[]::new),
                rawTypes(candidate.erasedParametersInInputOrder(), loader)));
        if (candidates.isEmpty()) {
            throw new IllegalArgumentException(
                    "No applicable named overload for " + location + " with targets " + targets + " and declared types "
                    + declaredTypes + ". Expected " + methods
                                .stream()
                                .map(ActionMethodDeclaration::signature)
                                .toList());
        }
        // A positional call could now choose an excluded overload or use the wrong argument layout.
        // Expose only the eligible signatures in XML order. In each forwarding body the statically
        // typed formal parameters pin the original method, including generic parameter relationships.
        String identity = location + "|" + targets + "|" + declaredTypes + "|" + resultType + "|" + observed;
        String bridge = "_cf$" + method + "$" + Sha256.hexDigest(identity.getBytes(StandardCharsets.UTF_8));
        Set<List<String>> erasures = new HashSet<>();
        boolean separateOwners =
                candidates
            .stream()
            .map(Candidate::erasedParametersInInputOrder)
            .anyMatch(types -> !erasures.add(types));
        StringBuilder source = new StringBuilder();
        List<String> importedOwners = new ArrayList<>();
        for (Candidate candidate : candidates) {
            if (separateOwners) {
                // Two source overloads can erase to the same signature once reordered. Static
                // imports let javac choose across unrelated owners without a declaration clash.
                String owner = bridge + "$" + importedOwners.size();
                importedOwners.add(owner);
                source
                    .append("    static final class ")
                    .append(owner)
                    .append(" {\n")
                    .append(candidate.forwarder(bridge, false, receiver, resultType, loader, observed).indent(4))
                    .append("    }\n");
            } else {
                source.append(candidate.forwarder(bridge, true, receiver, resultType, loader, observed));
            }
        }
        return new NamedActionMethod(method, order, bridge, source.toString(), importedOwners, observed);
    }

    private static List<Integer> inputOrder(List<String> names, Map<String, Integer> indices) {
        if (names.size() != indices.size()) {
            return null;
        }
        List<Integer> order = names.stream().map(indices::get).toList();
        return order.contains(null) || new HashSet<>(order).size() != names.size() ? null : order;
    }

    /**
     * Identifies calls requiring forwarding methods to isolate their eligible overloads.
     *
     * @return whether this call emits forwarding methods
     */
    public boolean usesBridge() {
        return bridgeName != null;
    }

    /**
     * Requires a generated boundary that separates Java argument and return conversions from the business call.
     * Direct fallback calls can be valid Java without providing this observation guarantee.
     */
    public void requireObservableBoundary() {
        if (!observed || !usesBridge()) {
            throw new IllegalArgumentException(
                    "Cannot observe a typed Java invocation boundary for method '" + methodName
                    + "'; use a publicly expressible method signature");
        }
    }

    /**
     * Generates a Java invocation with overload resolution restricted to the named contract.
     *
     * @param receiver Java expression obtaining the declared receiver
     * @param expressions already materialized Java variables in XML input order
     * @return Java invocation expression
     */
    public String call(String receiver, List<String> expressions) {
        return call(receiver, expressions, null);
    }

    public String call(String receiver, List<String> expressions, String boundary) {
        if (observed != (boundary != null)) {
            throw new IllegalArgumentException("Invocation boundary must match the generated binding");
        }
        if (!usesBridge()) {
            String arguments = inputOrder.stream().map(expressions::get).collect(Collectors.joining(", "));
            return receiver + "." + methodName + "(" + arguments + ")";
        }
        List<String> arguments = new ArrayList<>();
        arguments.add(receiver);
        if (observed) {
            arguments.add(boundary);
        }
        arguments.addAll(expressions);
        return bridgeName + "(\n                " + String.join(",\n                ", arguments) + ")";
    }

    /**
     * Supplies the forwarding signatures required by this call.
     *
     * @return Java members to emit once inside the generated caller, or the empty string for direct calls
     */
    public String declarations() {
        return declarations;
    }

    /**
     * Supplies imports when reordered overloads have identical Java erasures.
     *
     * @param caller fully qualified class name for the generated caller
     * @return static imports to emit after the package declaration
     */
    public String imports(String caller) {
        return importedOwners
            .stream()
            .map(owner -> "import static " + caller + "." + owner + "." + bridgeName + ";\n")
            .collect(Collectors.joining());
    }

    private static Class<?>[] rawTypes(List<String> names, ClassLoader loader) {
        return names
            .stream()
            .map(type -> DataTypes.getJavaClass(type, loader))
            .toArray(Class<?>[]::new);
    }

    private record Candidate(ActionMethodDeclaration method, List<Integer> order) {
        List<String> erasedParametersInInputOrder() {
            String[] ordered = new String[order.size()];
            for (int slot = 0; slot < order.size(); slot++) {
                ordered[order.get(slot)] = method.memberErasures().get(slot);
            }
            return List.of(ordered);
        }

        String forwarder(String name, boolean privateMethod, Class<?> receiver, String resultType, ClassLoader loader,
                boolean observed) {
            String[] parameters = new String[order.size()];
            for (int slot = 0; slot < order.size(); slot++) {
                int index = order.get(slot);
                parameters[index] = method.parameters().get(slot) + " _a" + index;
            }
            String args = order
                .stream()
                .map(index -> "_a" + index)
                .collect(Collectors.joining(", "));
            String result = method.result();
            if (!method.resultVisible()) {
                // Preserve Java's conversion check in the forwarding body. Compatible public
                // model types can expose a package-private return; discarded values remain capturable.
                result = resultType != null
                        && ClassUtils.isAssignable(DataTypes.getJavaClass(method.erasedResult(), loader),
                                DataTypes.getJavaClass(resultType, loader))
                        ? DataTypes.getJavaSourceTypeName(resultType, loader)
                        : "java.lang.Object";
            }
            String invocation = "_r." + method.typeArguments() + method.name() + "(" + args + ")";
            boolean returnsValue = !method.erasedResult().equals("void");
            List<String> formals = new ArrayList<>();
            formals.add(DataTypes.getJavaSourceTypeName(receiver) + " _r");
            if (observed) {
                formals.add("com.alibaba.compileflow.engine.core.runtime.action.InvocationBoundary _boundary");
            }
            formals.addAll(List.of(parameters));
            String body = observed
                    ? "_boundary.beginInvocation();\n        " + (returnsValue ? result + " _value = " : "")
                    + invocation + ";\n        _boundary.invocationReturned();"
                    + (returnsValue ? "\n        return _value;" : "")
                    : (returnsValue ? "return " : "") + invocation + ";";
            String prefix = "    " + (privateMethod ? "private " : "") + "static " + method.typeParameters() + result;
            String head = prefix + " " + name;
            if (head.length() > 115) {
                head = prefix + "\n        " + name;
            }
            return head + "(\n        " + String.join(",\n        ", formals) + "\n    )" + method.throwsClause()
                    + " {\n        " + body + "\n    }\n";
        }
    }
}
