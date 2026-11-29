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
package com.alibaba.compileflow.engine.core.model;

import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import java.util.List;
import java.util.Objects;

/**
 * Node container that also exposes a flat element list.
 *
 * @author yusu
 */
public interface ElementContainer<E extends Element, T extends TransitionNode<?>> extends NodeContainer<T> {
    List<E> getAllElements();

    void addElement(E element);

    default E getElement(String id) {
        String elementId = Objects.requireNonNull(id, "id");
        return getAllElements()
            .stream()
            .filter(element -> elementId.equals(element.getId()))
            .findFirst()
            .orElseThrow(() -> new CompileFlowException(ErrorCode.CF_VALIDATION_004,
                    "Undefined element, element id is " + elementId));
    }
}
