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
package com.alibaba.compileflow.engine.core.validation;

import com.alibaba.compileflow.engine.core.controlflow.StructuredControlFlowPlan;
import com.alibaba.compileflow.engine.core.model.FlowModel;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan;
import java.util.List;

/**
 * Internal source and format-semantic validation applied before Process runtime construction.
 *
 * @author yusu
 */
public interface FlowModelValidator {
    /**
     * Validates one parsed process model.
     *
     * @param flowModel parsed process model
     * @return validation failures, or an empty list when valid
     */
    List<ValidationFailure> validate(FlowModel<?> flowModel);

    /**
     * Validates format-specific obligations after normalization and shared control-flow analysis.
     *
     * <p>The supplied structure has already passed the common topology rules. Formats can reject
     * lowerings that would change their source semantics without repeating graph analysis.
     *
     * @param semanticPlan normalized Process semantics
     * @param structuredPlan validated shared control-flow facts
     * @return validation failures, or an empty list when no additional format rules apply
     */
    default List<ValidationFailure> validateSemantics(ProcessSemanticPlan semanticPlan,
            StructuredControlFlowPlan structuredPlan) {
        return List.of();
    }
}
