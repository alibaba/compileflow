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
 * Storage-independent public contract for CompileFlow Durable Process.
 *
 * <p>{@link com.alibaba.compileflow.durable.api.DurableProcessEngine} owns node-local resources and
 * exposes stable, borrowed operator and tooling views with one admission and shutdown boundary.</p>
 *
 * <p>The API exposes product commands, Run lifecycle, active work, Wait authority, Timeline,
 * Effect, and Outbox contracts in dedicated packages. Runtime cursors, lease tokens,
 * persistence rows, and disposable loaded process runtimes
 * intentionally remain outside this package.</p>
 *
 * <p>The supported TBBPM and BPMN Durable profiles are defined by the public
 * documentation. This API does not define a remote-worker protocol,
 * multi-region coordination, or provider-schema migration contract.</p>
 *
 * @author yusu
 */
package com.alibaba.compileflow.durable.api;
