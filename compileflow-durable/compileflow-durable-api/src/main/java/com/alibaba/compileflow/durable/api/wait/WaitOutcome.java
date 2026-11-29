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
package com.alibaba.compileflow.durable.api.wait;

/**
 * The recorded outcome used to resume one external Wait, optionally projected to a Process variable.
 *
 * <p>The outcome distinguishes accepted external completion from reaching the Wait deadline.
 * It does not describe business approval or business validity, and does not represent cancellation
 * or execution failure.</p>
 *
 * @author yusu
 */
public enum WaitOutcome {
    /**
     * External completion was accepted. Its typed payload may be empty or express a business rejection.
     */
    COMPLETED,
    /**
     * The Wait deadline was reached before external completion was accepted.
     */
    TIMED_OUT
}
