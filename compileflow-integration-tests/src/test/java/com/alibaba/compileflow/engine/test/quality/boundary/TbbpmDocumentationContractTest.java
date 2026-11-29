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
package com.alibaba.compileflow.engine.test.quality.boundary;

import com.alibaba.compileflow.engine.ProcessModelType;
import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessResult;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightOptions;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class TbbpmDocumentationContractTest {
    private static final Pattern XML_BLOCK = Pattern.compile("```xml\\R(.*?)\\R```", Pattern.DOTALL);
    private static final Pattern MARKDOWN_LINK = Pattern.compile("\\]\\(([^)]+)\\)");
    private static final Pattern CLASSPATH_DEFINITION = Pattern.compile(
            "ProcessDefinition\\.classpath\\(\\s*ProcessModelType\\.TBBPM,\\s*\"([^\"]+)\",\\s*\"([^\"]+)\"\\s*\\)");
    private static final Path PROJECT_ROOT = projectRoot();

    @Test
    void specificationExamplesPassTheExecutableContractInBothRuntimeModes() throws IOException {
        Set<String> specificationExamples =
                examples("docs/en/specifications/tbbpm.md", "docs/zh/specifications/tbbpm.md");

        assertThat(specificationExamples).hasSize(1);
        for (ProcessRuntimeMode mode : ProcessRuntimeMode.values()) {
            assertExecutable(specificationExamples.iterator().next(), Map.of("name", "Ada"), "greeting", "Hello, Ada",
                    mode);
        }
    }

    @Test
    void quickStartsReferenceTheSharedStandaloneExample() throws IOException {
        Path resources = PROJECT_ROOT.resolve("examples/standalone/src/main/resources");
        Path action = PROJECT_ROOT.resolve(
                "examples/standalone/src/main/java/com/alibaba/compileflow/examples/standalone/PricingService.java");
        for (String language : new String[] {"en", "zh"}) {
            Path guide = PROJECT_ROOT.resolve("docs/" + language + "/quick-start.md");
            String markdown = Files.readString(guide);
            Path definition = linkedExample(guide, markdown, "/flows/quote.bpm");
            assertThat(definition).isEqualTo(resources.resolve("flows/quote.bpm").toRealPath());
            assertThat(linkedExample(guide, markdown, "/PricingService.java")).isEqualTo(action.toRealPath());

            String code =
                    TbbpmXmlParser
                .getInstance()
                .parse(FlowSource.of("quick-start", Files.readAllBytes(definition)))
                .getCode();
            Matcher declaration = CLASSPATH_DEFINITION.matcher(markdown);
            assertThat(declaration.find()).as("TBBPM classpath definition in %s", guide).isTrue();
            assertThat(declaration.group(1)).isEqualTo(code);
            assertThat(resources.resolve(declaration.group(2)).toRealPath()).isEqualTo(definition);
            assertThat(declaration.find()).as("one TBBPM classpath definition in %s", guide).isFalse();
        }
        // scripts/verify_bom_consumers.py --case standalone packages and executes these shared sources
        // for both formats and runtime modes; this test binds the guides to that real consumer.
    }

    private static Path linkedExample(Path guide, String markdown, String suffix) throws IOException {
        Set<Path> targets = new LinkedHashSet<>();
        Matcher links = MARKDOWN_LINK.matcher(markdown);
        while (links.find()) {
            String target = links.group(1);
            if (target.endsWith(suffix)) {
                Path resolved = guide.getParent().resolve(target).normalize();
                assertThat(resolved).as("example linked from %s", guide).isRegularFile();
                targets.add(resolved.toRealPath());
            }
        }
        assertThat(targets).as("shared example %s in %s", suffix, guide).hasSize(1);
        return targets.iterator().next();
    }

    private static Set<String> examples(String... paths) throws IOException {
        Set<String> examples = new LinkedHashSet<>();
        for (String path : paths) {
            String markdown = Files.readString(PROJECT_ROOT.resolve(path));
            Matcher blocks = XML_BLOCK.matcher(markdown);
            String example = null;
            while (blocks.find()) {
                String xml = blocks.group(1).strip();
                if (xml.contains("<bpm ")) {
                    example = xml;
                    break;
                }
            }
            assertThat(example).as("TBBPM example in %s", path).isNotNull();
            examples.add(example);
        }
        return examples;
    }

    private static Path projectRoot() {
        Path directory = Path.of("").toAbsolutePath();
        while (directory != null && !Files.isDirectory(directory.resolve("docs/specs"))) {
            directory = directory.getParent();
        }
        if (directory == null) {
            throw new IllegalStateException("Cannot locate the CompileFlow project root");
        }
        return directory;
    }

    private static void assertExecutable(String xml, Map<String, Object> input, String outputName, Object expectedOutput,
            ProcessRuntimeMode mode) {
        String code = TbbpmXmlParser
            .getInstance()
            .parse(FlowSource.of("documentation", xml.getBytes(StandardCharsets.UTF_8)))
            .getCode();
        ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, code, xml);
        ProcessEngineConfig config = ProcessEngineConfig.builder().runtimeMode(mode).build();

        try (ProcessEngine engine = ProcessEngineFactory.create(config)) {
            ProcessPreflightReport preflight = engine
                .tooling()
                .preflight(definition, ProcessPreflightOptions.strict());
            assertThat(preflight.getOverallStatus())
                .withFailMessage(() -> "Preflight failed: "
                        + preflight.getItems().stream().map(ProcessPreflightReport.Item::getMessage).toList())
                .isEqualTo(ProcessPreflightReport.OverallStatus.PASS);

            ProcessResult<Map<String, Object>> result = engine.execute(definition, input);
            assertThat(result.isSuccess()).isTrue();
            assertThat(result.getOutput()).containsEntry(outputName, expectedOutput);
        }
    }
}
