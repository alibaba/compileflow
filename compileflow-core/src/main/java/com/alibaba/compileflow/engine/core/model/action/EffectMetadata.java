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
package com.alibaba.compileflow.engine.core.model.action;

/**
 * Public authoring name for metadata supplied to Durable Effect invocations.
 *
 * <p>Semantic plans represent the binding as a typed input source, independent of XML syntax.
 *
 * @author yusu
 */
public final class EffectMetadata {
    public static final String ID = "effectId";

    private EffectMetadata() {
    }

    /**
     * Returns whether the metadata name is the supported Effect identity.
     */
    public static boolean isId(String metadata) {
        return ID.equals(metadata);
    }
}
