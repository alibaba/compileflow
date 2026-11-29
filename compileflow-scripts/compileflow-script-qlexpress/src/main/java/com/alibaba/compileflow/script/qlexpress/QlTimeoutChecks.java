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
package com.alibaba.compileflow.script.qlexpress;

import com.alibaba.qlexpress4.api.parsecache.SerializableCatchEntry;
import com.alibaba.qlexpress4.api.parsecache.SerializableInstruction;
import com.alibaba.qlexpress4.api.parsecache.SerializableLambdaDefinition;
import com.alibaba.qlexpress4.api.parsecache.SerializableParseCache;
import com.alibaba.qlexpress4.api.parsecache.SerializableSource;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Completes the cooperative deadline checkpoints in QLExpress's public parse model.
 *
 * <p>Empty loop bodies, recursive functions and exception handlers must check their deadline on
 * entry. A whole instruction list is shifted together: QL jumps are relative, so their offsets,
 * source locations and stack requirements remain unchanged.
 */
final class QlTimeoutChecks {
    private QlTimeoutChecks() {
    }

    static void addAtLambdaEntries(SerializableParseCache cache) {
        var pending = new ArrayDeque<Node>();
        pending.add(new Node(cache.getMain(), null));
        while (!pending.isEmpty()) {
            Node node = pending.removeLast();
            Object value = node.value();
            if (value instanceof SerializableLambdaDefinition lambda) {
                List<SerializableInstruction> instructions = lambda.getInstructions();
                if (instructions.isEmpty() || !"CHECK_TIMEOUT".equals(instructions.get(0).getOpcode())) {
                    var check = new SerializableInstruction();
                    check.setOpcode("CHECK_TIMEOUT");
                    check.setSource(node.source());
                    check.setOperands(Map.of());
                    var checked = new ArrayList<SerializableInstruction>(instructions.size() + 1);
                    checked.add(check);
                    checked.addAll(instructions);
                    lambda.setInstructions(checked);
                }
                for (SerializableInstruction instruction : instructions) {
                    pending.add(new Node(instruction, node.source()));
                }
            } else if (value instanceof SerializableInstruction instruction) {
                pending.add(new Node(instruction.getOperands(), instruction.getSource()));
            } else if (value instanceof SerializableCatchEntry entry) {
                pending.add(new Node(entry.getHandler(), node.source()));
            } else if (value instanceof Map<?, ?> map) {
                for (Object child : map.values()) {
                    if (child != null) {
                        pending.add(new Node(child, node.source()));
                    }
                }
            } else if (value instanceof List<?> list) {
                for (Object child : list) {
                    if (child != null) {
                        pending.add(new Node(child, node.source()));
                    }
                }
            }
        }
    }

    private record Node(Object value, SerializableSource source) {}
}
