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
package com.alibaba.compileflow.durable.postgres;

import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.spi.admission.DurableAdmissionSupport;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;

/**
 * Explicit capability-forwarding engine view used by the admission contracts.
 */
final class AdmissionCapabilityTestSupport {
    private AdmissionCapabilityTestSupport() {
    }

    static DurableProcessEngine engineView(DurableProcessEngine delegate, boolean forwarding) {
        if (!forwarding) {
            return delegate;
        }
        if (!(delegate instanceof DurableAdmissionSupport)) {
            throw new IllegalArgumentException("Delegate must implement the admission capability");
        }
        return (DurableProcessEngine) Proxy.newProxyInstance(DurableProcessEngine.class.getClassLoader(), new Class<?>[] {DurableProcessEngine.class,
                DurableAdmissionSupport.class}, (proxy, method, arguments) -> {
            try {
                return method.invoke(delegate, arguments);
            } catch (InvocationTargetException failure) {
                throw failure.getCause();
            }
        });
    }
}
