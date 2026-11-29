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
package com.alibaba.compileflow.common.diagnostics;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/**
 * Bounded internal failure diagnostics without exception messages or business payloads.
 *
 * @author yusu
 */
public final class SafeFailureDiagnostics {
    private static final int MAX_CHARACTERS = 4096;
    private static final int MAX_CAUSES = 4;
    private static final int MAX_FRAMES = 6;

    private SafeFailureDiagnostics() {
    }

    /**
     * Returns at most 4096 characters of causal type and stack location information.
     * Exception messages, file names and suppressed exceptions are intentionally excluded.
     *
     * @param failure original internal failure, or null
     * @return bounded diagnostic text suitable for internal logs
     */
    public static String summarize(Throwable failure) {
        StringBuilder result = new StringBuilder();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Throwable current = failure;
        for (int depth = 0; current != null && depth < MAX_CAUSES; depth++) {
            if (!seen.add(current)) {
                result.append(" [cause cycle]");
                break;
            }
            if (depth > 0) {
                result.append(" <- ");
            }
            appendToken(result, current.getClass().getName());
            try {
                StackTraceElement[] frames = current.getStackTrace();
                if (frames != null) {
                    for (int index = 0; index < Math.min(frames.length, MAX_FRAMES); index++) {
                        StackTraceElement frame = frames[index];
                        if (frame == null) {
                            continue;
                        }
                        result.append(" at ");
                        appendToken(result, frame.getClassName());
                        result.append('.');
                        appendToken(result, frame.getMethodName());
                        result.append(':').append(frame.getLineNumber());
                    }
                    if (frames.length > MAX_FRAMES) {
                        result.append(" ...");
                    }
                }
                current = current.getCause();
            } catch (VirtualMachineError | ThreadDeath fatal) {
                throw fatal;
            } catch (Throwable unavailable) {
                result.append(" [diagnostic unavailable]");
                break;
            }
            if (result.length() >= MAX_CHARACTERS) {
                break;
            }
        }
        if (current != null) {
            result.append(" [truncated]");
        }
        if (result.length() > MAX_CHARACTERS) {
            result.setLength(MAX_CHARACTERS - 3);
            result.append("...");
        }
        return result.toString();
    }

    private static void appendToken(StringBuilder result, String token) {
        if (token == null) {
            return;
        }
        for (int index = 0; index < Math.min(token.length(), 160); index++) {
            char character = token.charAt(index);
            result.append(
                    (Character.isJavaIdentifierPart(character) && !Character.isIdentifierIgnorable(character)) || character == '.'
                    ? character
                    : '_');
        }
    }
}
