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
 * Script-language execution extension contracts.
 *
 * <p>Script executors are declared extensions that define language policy. Implementations are responsible
 * for enforcing their documented runtime access restrictions and resource limits. The extension
 * protocol itself does not provide a security sandbox.
 *
 * @author yusu
 */
package com.alibaba.compileflow.engine.spi.script;
