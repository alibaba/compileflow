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
package com.alibaba.compileflow.durable.api.control;

import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import java.util.Objects;

/**
 * A hold cause within the authority frozen on the original Run.
 *
 * @param runId original Run whose ordinary work admission is controlled
 * @param authorityId authority identity frozen in that Run's hold policy
 * @param cause exact scoped identity of the command that adds this cause
 */
public record RunHoldRef(ProcessRunId runId, String authorityId, ExternalControlRef cause) {
    public RunHoldRef {
        runId = Objects.requireNonNull(runId, "runId");
        authorityId = HoldMaterials.identity(authorityId, "authorityId");
        cause = Objects.requireNonNull(cause, "cause");
    }
}
