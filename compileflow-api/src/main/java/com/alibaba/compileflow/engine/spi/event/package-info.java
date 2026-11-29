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
 * Process lifecycle events and listener contracts.
 *
 * <p>Declared listener extensions are discovered when an engine is created. Listener
 * {@link RuntimeException RuntimeExceptions} are isolated from process execution and other listeners;
 * {@link Error} instances are not isolated. Events are best-effort observations, not business authority.
 *
 * @author yusu
 */
package com.alibaba.compileflow.engine.spi.event;
