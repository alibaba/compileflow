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
package com.alibaba.compileflow.examples.standalone;

import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import java.util.Map;

/** Runs the same member quote from both XML formats, with and without the discount. */
public final class MemberQuoteExample {
    private MemberQuoteExample() {
    }

    public static void main(String[] args) {
        var pricing = new PricingService();
        var components = new ProcessComponentResolver() {
            @Override
            public <T> T resolve(String name, Class<T> requiredType) {
                return "memberPricing".equals(name) && requiredType.isInstance(pricing)
                        ? requiredType.cast(pricing)
                        : ProcessComponentResolver.disabled().resolve(name, requiredType);
            }
        };
        for (var mode : ProcessRuntimeMode.values()) {
            for (var format : ProcessModelType.values()) {
                String file = format == ProcessModelType.TBBPM ? "flows/member-quote.bpm" : "flows/member-quote.bpmn";
                var definition = ProcessDefinition.classpath(format, "example.memberQuote", file);
                try (var engine = ProcessEngineFactory.create(ProcessEngineConfig.builder().runtimeMode(mode).build(),
                        components)) {
                    check(engine, definition, Map.of("units", 3, "unitPriceCents", 500, "shippingCents", 100), 1600);
                    check(engine, definition, Map.of("units", 3, "unitPriceCents", 500, "shippingCents", 100,
                            "member", true), 1450);
                    check(engine, definition, Map.of("units", 1, "unitPriceCents", 999, "member", true), 999);
                    check(engine, definition, Map.of("units", 2, "unitPriceCents", 500, "member", true), 900);
                    System.out.println(format + " " + mode + " passed all four quotes");
                }
            }
        }
    }

    private static void check(ProcessEngine engine, ProcessDefinition definition, Map<String, Object> inputs,
            int expectedCents) {
        var result = engine.execute(definition, inputs).orElseThrow();
        if (!Integer.valueOf(expectedCents).equals(result.get("totalCents"))) {
            throw new IllegalStateException("Expected " + expectedCents + " cents for " + inputs + ", got " + result);
        }
    }
}
