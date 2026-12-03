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
/**
 * Audited, revision-fenced commands for Durable Process authority transitions.
 *
 * <p>Commands require a nonnegative expected revision, an authenticated actor asserted by the host,
 * and a nonblank reason of at most 2,048 Unicode code points. Reasons are preserved exactly.
 * The optional audit correlation identity is absent only when null and is limited to 128 Unicode
 * code points. Validation does not authenticate the actor or redact audit material.</p>
 *
 * @author yusu
 */
package com.alibaba.compileflow.durable.api.command;
