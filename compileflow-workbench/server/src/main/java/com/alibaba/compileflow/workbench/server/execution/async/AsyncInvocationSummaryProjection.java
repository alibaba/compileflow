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
package com.alibaba.compileflow.workbench.server.execution.async;

/**
 * Closed repository projection for operational list rows.
 *
 * <p>Business input and result documents are read only by execution and detail paths.</p>
 */
interface AsyncInvocationSummaryProjection {
    String getInvocationId();

    String getProcessCode();

    String getStatus();

    int getAttempts();

    long getTotalAttempts();

    int getRedriveCount();

    int getMaxAttempts();

    long getRetryDelayMs();

    long getAvailableAt();

    long getCreatedAt();

    long getUpdatedAt();

    Long getStartedAt();

    Long getCompletedAt();

    String getTraceId();

    Long getLeaseUntil();

    String getErrorMessage();

    String getErrorCode();

    Long getDurationMs();

    String getRoutingJson();
}
