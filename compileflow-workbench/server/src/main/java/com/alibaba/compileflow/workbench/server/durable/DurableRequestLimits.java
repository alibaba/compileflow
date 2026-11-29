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
package com.alibaba.compileflow.workbench.server.durable;

import com.alibaba.compileflow.workbench.server.api.ApiProblemException;
import com.alibaba.compileflow.workbench.server.config.WorkbenchExecutionProperties;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Separate no-queue budgets; permits remain held until work actually ends, including after client disconnect.
 */
@Component
public final class DurableRequestLimits {
    private final Semaphore admission;
    private final Semaphore preflight;
    private final Semaphore queries;
    private final Semaphore operations;

    public DurableRequestLimits(WorkbenchExecutionProperties properties) {
        admission = new Semaphore(properties.admissionConcurrency());
        preflight = new Semaphore(properties.preflightConcurrency());
        queries = new Semaphore(properties.queryConcurrency());
        operations = new Semaphore(properties.operatorConcurrency());
    }

    public <T> T admit(Supplier<T> work) {
        return run(admission, work);
    }

    public <T> T prepare(Supplier<T> work) {
        return run(preflight, work);
    }

    public <T> T query(Supplier<T> work) {
        return run(queries, work);
    }

    public <T> T operate(Supplier<T> work) {
        return run(operations, work);
    }

    private static <T> T run(Semaphore budget, Supplier<T> work) {
        if (!budget.tryAcquire()) {
            throw ApiProblemException.of(HttpStatus.TOO_MANY_REQUESTS, "DURABLE_CAPACITY_EXHAUSTED",
                    "Durable request capacity exhausted", "Retry after the current operations finish");
        }
        try {
            return work.get();
        } finally {
            budget.release();
        }
    }
}
