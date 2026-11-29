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
package com.alibaba.compileflow.durable.api.effect;

/**
 * Redaction-safe reason why an Effect was released before application invocation.
 *
 * <p>This is operational evidence only. It does not participate in Process
 * identity, recovery authority, or business outcome.</p>
 *
 * @author yusu
 */
public enum EffectReadinessCode {
    PROCESS_RUNTIME_NOT_READY,
    ACTION_NOT_READY,
    RECONCILE_ACTION_NOT_READY
}
