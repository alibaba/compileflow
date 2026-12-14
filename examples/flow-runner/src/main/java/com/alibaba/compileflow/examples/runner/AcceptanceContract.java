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
package com.alibaba.compileflow.examples.runner;

import com.alibaba.compileflow.common.codec.Sha256;
import com.alibaba.compileflow.engine.ProcessDefinition;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A bounded set of independently supplied inputs and output relations. No executable expressions.
 */
record AcceptanceContract(String sha256, List<Probe> probes) {
    private static final int MAX_SAMPLES = 256;
    private static final Pattern ID = Pattern.compile("[A-Za-z][A-Za-z0-9_-]{0,63}");

    enum Kind {
        UNCHANGED,
        MAX_INCREASE,
        MAX_DECREASE,
        NON_DECREASING
    }

    record Rule(Kind kind, String field, BigDecimal limit) {}

    record Input(String at, byte[] bytes) {}

    record Probe(String id, String vary, List<Input> inputs, List<Rule> rules) {}

    static final class Invalid extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        Invalid(String message) {
            super(message);
        }
    }

    static AcceptanceContract read(Path file, ProcessDefinition.Inline definition, String expectedDigest) {
        try {
            String source = FlowRunner.readUtf8(file, 1024 * 1024);
            String digest = Sha256.hexDigest(source.getBytes(StandardCharsets.UTF_8));
            require(expectedDigest == null || digest.equals(expectedDigest),
                    "SHA-256 does not match the required contract.");
            return new AcceptanceContract(digest, parse(source, definition));
        } catch (IOException | JacksonException invalid) {
            throw new Invalid("Expected a readable UTF-8 JSON object within 1 MiB with unique keys.");
        }
    }

    private static List<Probe> parse(String source, ProcessDefinition.Inline definition) {
        JsonNode root = FlowRunner.JSON.readTree(source);
        require(root != null && root.isObject() && root.size() == 4 && root.path("schemaVersion").isInt()
                && root.path("schemaVersion").intValue() == 1, "Expected schemaVersion 1, model, code and probes.");
        require(text(root, "model").equals(definition.modelType().name())
                && text(root, "code").equals(definition.code()), "The contract must target the compared model and code.");
        JsonNode array = root.path("probes");
        require(array.isArray() && !array.isEmpty() && array.size() <= 32, "Expected 1 to 32 probes.");
        Set<String> ids = new HashSet<>();
        List<Probe> probes = new ArrayList<>();
        int remaining = MAX_SAMPLES;
        for (JsonNode node : array) {
            try {
                Probe probe = probe(node, remaining);
                require(ids.add(probe.id()), "Duplicate probe id.");
                remaining -= probe.inputs().size();
                probes.add(probe);
            } catch (Invalid invalid) {
                throw new Invalid("Probe " + (probes.size() + 1) + ". " + invalid.getMessage());
            }
        }
        return List.copyOf(probes);
    }

    private static Probe probe(JsonNode node, int remaining) {
        boolean sweep = node.has("vary");
        require(node.isObject() && node.size() == (sweep ? 4 : 3) && node.path("input").isObject(),
                "Expected id, input, rules and optionally vary.");
        String id = text(node, "id");
        require(ID.matcher(id).matches(), "Use an ASCII identifier starting with a letter, up to 64 characters.");
        var input = (ObjectNode) node.get("input");
        var rules = rules(node.path("rules"), sweep);
        require(remaining > 0, "At most 256 inputs across all probes.");
        if (!sweep) {
            return new Probe(id, null, List.of(sample(null, input)), rules);
        }
        var vary = node.path("vary");
        require(vary.isObject() && vary.size() == 4, "Expected vary with field, from, to and step.");
        String field = text(vary, "field");
        require(!input.has(field), "The varied field must not appear in the fixed input.");
        BigInteger from = integer(vary, "from");
        BigInteger to = integer(vary, "to");
        BigInteger step = integer(vary, "step");
        require(from.compareTo(to) < 0 && step.signum() > 0, "Use increasing endpoints and a positive step.");
        BigInteger[] span = to.subtract(from).divideAndRemainder(step);
        require(span[1].signum() == 0, "The step must reach the inclusive endpoint exactly.");
        require(span[0].compareTo(BigInteger.valueOf(remaining)) < 0, "At most 256 inputs across all probes.");
        var inputs = new ArrayList<Input>();
        ObjectNode next = input.deepCopy();
        for (BigInteger n = from; n.compareTo(to) <= 0; n = n.add(step)) {
            next.put(field, n);
            inputs.add(sample(n.toString(), next));
        }
        return new Probe(id, field, List.copyOf(inputs), rules);
    }

    private static Input sample(String at, ObjectNode input) {
        byte[] bytes = FlowCases.inputBytes(input);
        require(bytes.length <= 16 * 1024, "Each expanded input must fit in 16 KiB.");
        return new Input(at, bytes);
    }

    private static List<Rule> rules(JsonNode array, boolean sweep) {
        require(array.isArray() && !array.isEmpty() && array.size() <= 16, "Expected 1 to 16 rules.");
        List<Rule> rules = new ArrayList<>();
        for (JsonNode node : array) {
            Kind kind;
            try {
                kind = Kind.valueOf(text(node, "kind"));
            } catch (IllegalArgumentException invalid) {
                throw new Invalid("Unknown or missing rule kind.");
            }
            String field = text(node, "field");
            require(rules
                .stream()
                .noneMatch(r -> r.kind() == kind && r.field().equals(field)), "Duplicate rule.");
            require(sweep || kind != Kind.NON_DECREASING, "NON_DECREASING requires vary.");
            boolean bounded = kind == Kind.MAX_INCREASE || kind == Kind.MAX_DECREASE;
            require(node.size() == (bounded ? 3 : 2), "Only MAX_INCREASE and MAX_DECREASE require a limit.");
            BigDecimal limit = null;
            if (bounded) {
                require(node.path("limit").isNumber(), "Expected a numeric limit.");
                limit = node.get("limit").decimalValue();
                require(limit.signum() >= 0 && supported(limit), "Expected a nonnegative limit within decimal bounds.");
            }
            rules.add(new Rule(kind, field, limit));
        }
        return List.copyOf(rules);
    }

    // Bound decimal expansion in both exact subtraction and plain-text reports.
    static boolean supported(BigDecimal value) {
        return value.precision() <= 1000 && value.scale() >= -1000 && value.scale() <= 1000;
    }

    private static BigInteger integer(JsonNode node, String key) {
        JsonNode value = node.path(key);
        require(value.isIntegralNumber() && value.canConvertToLong(),
                "Expected a signed 64-bit integer for " + key + ".");
        return value.bigIntegerValue();
    }

    private static String text(JsonNode node, String key) {
        JsonNode value = node.path(key);
        require(value.isString() && !value.asString().isBlank(), "Expected a nonblank string for " + key + ".");
        return value.asString();
    }

    private static void require(boolean valid, String message) {
        if (!valid) {
            throw new Invalid(message);
        }
    }
}
