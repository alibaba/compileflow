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
package com.alibaba.compileflow.engine.core.xml.parser;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.core.model.Element;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamReader;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

class AbstractFlowStreamParserTest {
    @Test
    void unqualifiedAttributeLookupDoesNotFallBackToAnotherNamespace() throws Exception {
        String xml = "<flow xmlns=\"urn:flow\" xmlns:ext=\"urn:extension\" ext:name=\"extension\"/>";
        XMLStreamReader reader = XMLInputFactory.newDefaultFactory().createXMLStreamReader(new StringReader(xml));
        try {
            reader.nextTag();
            XmlStreamReaderSource source = XmlStreamReaderSource.of(reader);
            assertThat(source.getString("name")).isNull();
            assertThat(source.getString("urn:extension", "name")).isEqualTo("extension");
        } finally {
            reader.close();
        }
    }

    @Test
    void sameLocalAttributeNamesRemainDistinctRegardlessOfPrefixOrOrder() throws Exception {
        String xml =
                "<flow xmlns=\"urn:flow\" xmlns:other=\"http://www.compileflow.org\""
                + " other:name=\"extension\" name=\"standard\"/>";
        XMLStreamReader reader = XMLInputFactory.newDefaultFactory().createXMLStreamReader(new StringReader(xml));
        try {
            reader.nextTag();
            XmlStreamReaderSource source = XmlStreamReaderSource.of(reader);
            assertThat(source.getString("name")).isEqualTo("standard");
            assertThat(source.getString("", "name")).isEqualTo("standard");
            assertThat(source.getCfString("name")).isEqualTo("extension");
        } finally {
            reader.close();
        }
    }

    @ParameterizedTest
    @EnumSource(SchemaValidation.class)
    void rejectsDoctypeEvenWithoutEntityReferences(SchemaValidation validation) {
        TraversingParser parser = new TraversingParser() {
            @Override
            protected String getXSD() {
                return "xsd/nesting-test.xsd";
            }
        };
        FlowSource source = FlowSource.of("flow", "<!DOCTYPE flow><flow/>".getBytes(StandardCharsets.UTF_8));
        assertThatExceptionOfType(CompileFlowException.class)
            .isThrownBy(() -> parser.parse(source, validation))
            .satisfies(failure -> assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.CF_VALIDATION_002))
            .withMessageContaining("DOCTYPE");
    }

    @ParameterizedTest
    @ValueSource(strings = {"<flow/><another/>", "<flow/>trailing"})
    void consumesTheWholeDocumentEvenWhenTheModelReaderStopsAtTheRootEnd(String xml) {
        assertThatExceptionOfType(CompileFlowException.class)
            .isThrownBy(() -> new TraversingParser()
                .parse(FlowSource.of("flow", xml.getBytes(StandardCharsets.UTF_8)), SchemaValidation.DISABLED))
            .satisfies(failure -> assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.CF_VALIDATION_002));
    }

    @Test
    void schemaValidationEnforcesTheSameNestingBudget() {
        TraversingParser parser = new TraversingParser() {
            @Override
            protected String getXSD() {
                return "xsd/nesting-test.xsd";
            }
        };
        String xml = "<flow>".repeat(5000) + "</flow>".repeat(5000);
        assertThatExceptionOfType(CompileFlowException.class)
            .isThrownBy(() -> parser.parse(FlowSource.of("deep", xml.getBytes(StandardCharsets.UTF_8))))
            .satisfies(failure -> assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.CF_VALIDATION_002))
            .withMessageContaining("128");
        String accepted = "<flow>".repeat(128) + "</flow>".repeat(128);
        assertThat(parser.parse(FlowSource.of("bounded", accepted.getBytes(StandardCharsets.UTF_8)))).isEqualTo(
                "parsed");
    }

    @Test
    void rejectsDeepXmlBeforeRecursiveModelParsingEvenWithoutSchemaValidation() {
        String xml = "<flow>".repeat(5000) + "</flow>".repeat(5000);
        assertThatExceptionOfType(CompileFlowException.class)
            .isThrownBy(() -> new TraversingParser()
                .parse(FlowSource.of("deep", xml.getBytes(StandardCharsets.UTF_8)), SchemaValidation.DISABLED))
            .satisfies(failure -> assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.CF_VALIDATION_002))
            .withMessageContaining("128");
    }

    @Test
    void permitsWideDocumentsWithinTheNestingBudget() {
        String xml = "<flow>" + "<task/>".repeat(5000) + "</flow>";
        TraversingParser parser = new TraversingParser() {
            @Override
            protected String parseFlowModel(XmlSource source) throws Exception {
                source.hasNext();
                source.skipCurrentElement();
                return "parsed";
            }
        };
        assertThat(parser.parse(FlowSource.of("wide", xml.getBytes(StandardCharsets.UTF_8)), SchemaValidation.DISABLED))
            .isEqualTo("parsed");
    }

    @Test
    void flowSourceRequiresACanonicalProcessCode() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> FlowSource.of("order code", new byte[0]))
            .withMessageContaining("code must start with an ASCII letter or digit");
    }

    @Test
    void classifiesMalformedXmlAsDefinitionValidationFailureWhenSchemaValidationIsDisabled() {
        FlowSource source = FlowSource.of("order", "<flow><task></flow>".getBytes(StandardCharsets.UTF_8));

        assertThatExceptionOfType(CompileFlowException.class)
            .isThrownBy(() -> new TraversingParser().parse(source, SchemaValidation.DISABLED))
            .satisfies(failure -> assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.CF_VALIDATION_002));
    }

    @Test
    void classifiesNestedMarkupInTextOnlyElementAsDefinitionValidationFailure() throws Exception {
        XMLStreamReader reader =
                XMLInputFactory
            .newDefaultFactory()
            .createXMLStreamReader(new StringReader("<value>text<child/></value>"));
        reader.nextTag();
        XmlStreamReaderSource source = XmlStreamReaderSource.of(reader);

        try {
            assertThatExceptionOfType(CompileFlowException.class)
                .isThrownBy(source::getElementText)
                .satisfies(failure -> assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.CF_VALIDATION_002));
        } finally {
            reader.close();
        }
    }

    @Test
    void classifiesParserContractViolationsAsDefinitionValidationFailures() {
        FlowSource source = FlowSource.of("order", "<flow/>".getBytes(StandardCharsets.UTF_8));
        TraversingParser parser = new TraversingParser() {
            @Override
            protected String parseFlowModel(XmlSource xmlSource) {
                throw new IllegalArgumentException("invalid element contract");
            }
        };

        assertThatExceptionOfType(CompileFlowException.class)
            .isThrownBy(() -> parser.parse(source, SchemaValidation.DISABLED))
            .satisfies(failure -> assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.CF_VALIDATION_002));
    }

    @Test
    void schemaCleanupRetainsSharedCloseFailureAndClosesEveryImportedStream() throws Exception {
        IOException closeFailure = new IOException("schema stream close failed");
        Map<String, Integer> closeCounts = new LinkedHashMap<>();
        String rootSchema =
                """
                <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema">
                    <xs:include schemaLocation="first.xsd"/>
                    <xs:include schemaLocation="second.xsd"/>
                    <xs:include schemaLocation="third.xsd"/>
                    <xs:element name="flow" type="xs:string"/>
                </xs:schema>
                """;
        class SchemaResourceClassLoader extends ClassLoader {
            SchemaResourceClassLoader() {
                super(SchemaCloseFailureParser.class.getClassLoader());
            }

            Class<?> parserType() throws IOException {
                String name = SchemaCloseFailureParser.class.getName();
                try (InputStream source = getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                    assertThat(source).isNotNull();
                    byte[] bytes = source.readAllBytes();
                    return defineClass(name, bytes, 0, bytes.length);
                }
            }

            @Override
            public URL getResource(String name) {
                if (!name.startsWith("schema-close/")) {
                    return super.getResource(name);
                }
                try {
                    return new URL(null, "schema-close:/" + name, new URLStreamHandler() {
                        @Override
                        protected URLConnection openConnection(URL url) {
                            return new URLConnection(url) {
                                @Override
                                public void connect() {}

                                @Override
                                public InputStream getInputStream() {
                                    if (name.equals("schema-close/root.xsd")) {
                                        return new ByteArrayInputStream(rootSchema.getBytes(StandardCharsets.UTF_8));
                                    }
                                    closeCounts.put(name, 0);
                                    return new InputStream() {
                                        @Override
                                        public int read() throws IOException {
                                            // Failure before Xerces registers a Reader leaves cleanup to the resolver.
                                            throw new IOException("schema stream read failed");
                                        }

                                        @Override
                                        public void close() throws IOException {
                                            closeCounts.merge(name, 1, Integer::sum);
                                            throw closeFailure;
                                        }
                                    };
                                }
                            };
                        }
                    });
                } catch (IOException failure) {
                    throw new IllegalStateException(failure);
                }
            }
        }
        SchemaResourceClassLoader loader = new SchemaResourceClassLoader();
        AbstractFlowStreamParser<?> parser =
                (AbstractFlowStreamParser<?>) loader.parserType().getConstructor().newInstance();
        assertThat(parser.getClass().getClassLoader()).isSameAs(loader);

        assertThatExceptionOfType(CompileFlowException.class)
            .isThrownBy(() -> parser.parse(FlowSource.of("flow", "<flow>value</flow>".getBytes(StandardCharsets.UTF_8))))
            .satisfies(failure -> {
                assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.CF_RESOURCE_002);
                assertThat(failure.getCause()).isSameAs(closeFailure);
                assertThat(failure.getSuppressed()).isEmpty();
            });
        assertThat(closeFailure.getSuppressed()).isEmpty();
        assertThat(closeCounts).containsOnlyKeys("schema-close/first.xsd", "schema-close/second.xsd",
                "schema-close/third.xsd");
        assertThat(closeCounts.values()).containsOnly(1);
    }

    public static final class SchemaCloseFailureParser extends AbstractFlowStreamParser<String> {
        @Override
        protected String parseFlowModel(XmlSource source) {
            return "parsed";
        }

        @Override
        protected AbstractFlowElementParserRegistry getFlowElementParserRegistry() {
            throw new UnsupportedOperationException("Not used by this test");
        }

        @Override
        protected String convertToFlowModel(Element top) {
            throw new UnsupportedOperationException("Not used by this test");
        }

        @Override
        protected String getXSD() {
            return "schema-close/root.xsd";
        }
    }

    private static class TraversingParser extends AbstractFlowStreamParser<String> {
        @Override
        protected String parseFlowModel(XmlSource xmlSource) throws Exception {
            while (xmlSource.hasNext()) {
                xmlSource.nextElementName();
            }
            return "parsed";
        }

        @Override
        protected AbstractFlowElementParserRegistry getFlowElementParserRegistry() {
            throw new UnsupportedOperationException("Not used by this test");
        }

        @Override
        protected String convertToFlowModel(Element top) {
            throw new UnsupportedOperationException("Not used by this test");
        }

        @Override
        protected String getXSD() {
            throw new UnsupportedOperationException("Not used by this test");
        }
    }
}
