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
package com.alibaba.compileflow.durable.runtime.kernel;

import java.util.Objects;

/**
 * Transient control target within a Machine Turn. Only a Node may become a resume coordinate;
 * iteration completion and terminal failure are execution outcomes, not element identities.
 * Shared by the interpreter, generated programs and parallel iteration coordinator.
 *
 * @author yusu
 */
public sealed interface FrontierTarget
        permits FrontierTarget.Node, FrontierTarget.IterationEnd, FrontierTarget.Failure {
    record Node(String elementId) implements FrontierTarget {
        public Node {
            Objects.requireNonNull(elementId, "elementId");
        }
    }

    record IterationEnd(String loopId) implements FrontierTarget {
        public IterationEnd {
            Objects.requireNonNull(loopId, "loopId");
        }
    }

    record Failure(FrontierStepResult.Failed outcome) implements FrontierTarget {
        public Failure {
            Objects.requireNonNull(outcome, "outcome");
        }
    }
}
