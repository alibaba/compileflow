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
import com.alibaba.compileflow.examples.runner.FlowCases.Outcome;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Keep names, business data and exceptions out of reports. Input digests are opt-in.
 */
record FlowCaseReport(List<Result> results) {
    enum Format {
        JSON,
        JUNIT,
        BOUND_JUNIT;
        static Format parse(String[] args) {
            if (args.length < 6 || !"--cases".equals(args[4])) {
                return null;
            }
            if (args.length == 6) {
                return JSON;
            }
            if (!"--junit".equals(args[6])) {
                return null;
            }
            if (args.length == 7) {
                return JUNIT;
            }
            return args.length == 8 && "--bind-inputs".equals(args[7]) ? BOUND_JUNIT : null;
        }
    }

    record Binding(String definition, String cases) {
        static Binding of(ProcessDefinition.Inline source, String cases) {
            // Version 1 frames the model and validated single-line code before the original XML.
            String header = source.modelType().name() + "\n" + source.code() + "\n";
            return new Binding(Sha256.hexDigest((header + source.content()).getBytes(StandardCharsets.UTF_8)),
                    Sha256.hexDigest(cases.getBytes(StandardCharsets.UTF_8)));
        }

        void appendTo(StringBuilder xml) {
            xml
                .append("  <properties>\n")
                .append("    <property name=\"compileflow.binding\" value=\"1\"/>\n")
                .append("    <property name=\"compileflow.definition.sha256\" value=\"")
                .append(definition)
                .append("\"/>\n")
                .append("    <property name=\"compileflow.cases.sha256\" value=\"")
                .append(cases)
                .append("\"/>\n  </properties>\n");
        }
    }

    record Result(Outcome compiled, Outcome interpreted) {
        boolean passed() {
            return compiled == Outcome.PASS && interpreted == Outcome.PASS;
        }

        boolean error() {
            return error(compiled) || error(interpreted);
        }

        private static boolean error(Outcome outcome) {
            return switch (outcome) {
                case PASS, TRIGGER, OUTPUT_MISMATCH -> false;
                default -> true;
            };
        }

        String description() {
            return "COMPILED " + compiled + " INTERPRETED " + interpreted;
        }
    }

    int write(Format format, Binding binding, PrintStream out) {
        long passed = results.stream().filter(Result::passed).count();
        long failed = results.size() - passed;
        if (format != Format.JSON) {
            out.writeBytes(xml(failed, binding).getBytes(StandardCharsets.UTF_8));
        } else {
            out.println("{\"passed\":" + passed + ",\"failed\":" + failed + "}");
        }
        return !out.checkError() && failed == 0 ? 0 : 1;
    }

    // Only fixed labels, enum names, integer counters and optional hex digests enter the XML.
    private String xml(long failed, Binding binding) {
        long errors = results.stream().filter(Result::error).count();
        StringBuilder xml = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        xml
            .append("<testsuite name=\"CompileFlow\" tests=\"")
            .append(results.size())
            .append("\" failures=\"")
            .append(failed - errors)
            .append("\" errors=\"")
            .append(errors)
            .append("\" skipped=\"0\">\n");
        if (binding != null) {
            binding.appendTo(xml);
        }
        int number = 0;
        for (Result result : results) {
            xml.append("  <testcase classname=\"CompileFlow\" name=\"case-").append(++number).append("\">\n");
            String status = result.description();
            if (!result.passed()) {
                String tag = result.error() ? "error" : "failure";
                xml
                    .append("    <")
                    .append(tag)
                    .append(" type=\"CompileFlow\" message=\"")
                    .append(status)
                    .append("\">")
                    .append(status)
                    .append("</")
                    .append(tag)
                    .append(">\n");
            }
            xml.append("    <system-out>").append(status).append("</system-out>\n  </testcase>\n");
        }
        return xml.append("</testsuite>\n").toString();
    }
}
