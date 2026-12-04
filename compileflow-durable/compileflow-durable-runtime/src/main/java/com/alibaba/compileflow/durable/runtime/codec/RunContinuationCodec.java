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
package com.alibaba.compileflow.durable.runtime.codec;

import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.InvalidDurableStateException;
import com.alibaba.compileflow.common.text.UnicodeText;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierId;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.RunContinuation;
import com.alibaba.compileflow.durable.runtime.kernel.RunContinuation.ProcessInvocation;
import com.alibaba.compileflow.durable.runtime.kernel.RunContinuation.ProcessCallSite;
import com.alibaba.compileflow.durable.runtime.kernel.RunContinuation.ReturnAddress;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Opaque persisted encoding of a same-Run Process-call continuation.
 *
 * @author yusu
 */
public final class RunContinuationCodec {
    // CFRC
    private static final int MAGIC = 0x43465243;
    private static final int FORMAT_VERSION = 1;

    public byte[] encode(RunContinuation continuation, Function<UUID, DurableValueSerializer> schemaResolver) {
        Function<UUID, DurableValueSerializer> schemas = Objects.requireNonNull(schemaResolver, "schemaResolver");
        Set<ReturnAddress> checkpoints = new HashSet<>();
        byte[] encoded = encodeMembers(continuation, invocation -> {
            DurableValueSerializer schema = requireSchema(schemas, invocation.processId());
            collectCallCheckpoints(invocation, schema, checkpoints);
            return schema.encode(invocation.continuation());
        });
        validateCallCheckpoints(continuation.invocations(), checkpoints);
        return encoded;
    }

    /**
     * Writes the initial root from one captured input snapshot, without a second user-value encoding.
     */
    public byte[] encodeStart(UUID rootProcessId, Map<ProcessCallSite, UUID> callTargets, byte[] rootContinuation) {
        Objects.requireNonNull(rootContinuation, "rootContinuation");
        RunContinuation start = RunContinuation.start(rootProcessId, ContinuationSnapshot.start(Map.of()), callTargets);
        return encodeMembers(start, ignored -> rootContinuation);
    }

    private byte[] encodeMembers(RunContinuation continuation, Function<ProcessInvocation, byte[]> encoder) {
        RunContinuation value = Objects.requireNonNull(continuation, "continuation");
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream output = new DataOutputStream(bytes);
            output.writeInt(MAGIC);
            output.writeInt(FORMAT_VERSION);
            List<Map.Entry<ProcessCallSite, UUID>> processCallTargets = value
                .processCallTargets()
                .entrySet()
                .stream()
                .sorted(Comparator
                    .comparing((Map.Entry<ProcessCallSite, UUID> entry) -> entry.getKey().callerProcessId())
                    .thenComparing(entry -> entry.getKey().callSiteId()))
                .toList();
            output.writeInt(processCallTargets.size());
            for (Map.Entry<ProcessCallSite, UUID> call : processCallTargets) {
                writeUuid(output, call.getKey().callerProcessId());
                writeText(output, call.getKey().callSiteId());
                UUID calledProcessId = Objects.requireNonNull(call.getValue(), "calledProcessId");
                writeUuid(output, calledProcessId);
            }
            output.writeLong(value.nextInvocationId());
            output.writeInt(value.invocations().size());
            for (ProcessInvocation invocation : value.invocations()) {
                output.writeLong(invocation.invocationId());
                writeUuid(output, invocation.processId());
                ReturnAddress returnAddress = invocation.returnAddress();
                output.writeBoolean(returnAddress != null);
                if (returnAddress != null) {
                    output.writeLong(returnAddress.invocationId());
                    writeText(output, returnAddress.frontierId().value());
                    writeText(output, returnAddress.elementId());
                }
                byte[] memberContinuation = encoder.apply(invocation);
                writeBytes(output, memberContinuation);
            }
            output.flush();
            byte[] encoded = bytes.toByteArray();
            if (encoded.length == 0 || encoded.length > DurableStore.Envelope.MAX_PAYLOAD_BYTES) {
                throw new DurableEncodingLimitException("Run continuation exceeds the Durable envelope limit");
            }
            return encoded;
        } catch (IOException impossible) {
            throw new IllegalStateException("In-memory Run continuation encoding failed", impossible);
        }
    }

    /**
     * Decodes retained state for the claimed root Process. The resolver supplies the exact
     * persisted value schema for each active invocation; executable programs are not required.
     */
    public RunContinuation decode(byte[] source, UUID expectedRootProcessId,
            Function<UUID, DurableValueSerializer> schemaResolver) {
        UUID rootProcessId = Objects.requireNonNull(expectedRootProcessId, "expectedRootProcessId");
        Objects.requireNonNull(source, "source");
        if (source.length == 0 || source.length > DurableStore.Envelope.MAX_PAYLOAD_BYTES) {
            throw new InvalidDurableStateException("Run continuation byte length is invalid");
        }
        byte[] bytes = source.clone();
        Function<UUID, DurableValueSerializer> schemas = Objects.requireNonNull(schemaResolver, "schemaResolver");
        try {
            DataInputStream input = new DataInputStream(new ByteArrayInputStream(bytes));
            if (input.readInt() != MAGIC) {
                throw new InvalidDurableStateException("Run continuation format is unsupported");
            }
            if (input.readInt() != FORMAT_VERSION) {
                throw new InvalidDurableStateException("Run continuation format is unsupported");
            }
            Map<ProcessCallSite, UUID> processCallTargets = new LinkedHashMap<>();
            int callCount = readNonNegativeCount(input, RunContinuation.MAX_PROCESS_CALL_TARGETS);
            for (int index = 0; index < callCount; index++) {
                UUID callerProcessId = readUuid(input);
                String callSiteId = readText(input, 128);
                ProcessCallSite site = structural(() -> new ProcessCallSite(callerProcessId, callSiteId));
                UUID calledProcessId = readUuid(input);
                if (processCallTargets.putIfAbsent(site, calledProcessId) != null) {
                    throw new InvalidDurableStateException("Run continuation contains duplicate Process call bindings");
                }
            }
            long nextInvocationId = input.readLong();
            int invocationCount = readCount(input, RunContinuation.MAX_INVOCATIONS);
            List<EncodedInvocation> encoded = new ArrayList<>(invocationCount);
            Map<Long, EncodedInvocation> byId = new LinkedHashMap<>();
            for (int index = 0; index < invocationCount; index++) {
                long invocationId = input.readLong();
                UUID processId = readUuid(input);
                if (invocationId < 0 || invocationId >= nextInvocationId || byId.containsKey(invocationId)) {
                    throw new InvalidDurableStateException("Process invocation identities must be unique and allocated");
                }
                if (invocationId == 0 && !rootProcessId.equals(processId)) {
                    throw new InvalidDurableStateException("Run continuation root does not match the claimed Process");
                }
                ReturnAddress returnAddress = null;
                int returnAddressPresent = input.readUnsignedByte();
                if (returnAddressPresent > 1) {
                    throw new InvalidDurableStateException("Run continuation return address marker is invalid");
                }
                if (returnAddressPresent == 1) {
                    long parentInvocationId = input.readLong();
                    String parentFrontierId = readText(input, 128);
                    String elementId = readText(input, 128);
                    returnAddress = structural(() -> new ReturnAddress(parentInvocationId,
                            new FrontierId(parentFrontierId), elementId));
                }
                if ((invocationId == 0) != (returnAddress == null)) {
                    throw new InvalidDurableStateException("Only the root Process invocation omits a return address");
                }
                byte[] memberContinuation = readBytes(input, DurableStore.Envelope.MAX_PAYLOAD_BYTES);
                EncodedInvocation member =
                        new EncodedInvocation(invocationId, processId, returnAddress, memberContinuation);
                encoded.add(member);
                byId.put(invocationId, member);
            }
            if (!byId.containsKey(0L)) {
                throw new InvalidDurableStateException("Run continuation must contain the root Process invocation");
            }
            if (input.read() != -1) {
                throw new InvalidDurableStateException("Run continuation contains trailing bytes");
            }
            // Reject invalid call ownership and bindings before loading any schemas or application values.
            // Parent frontier checkpoints are validated by the complete kernel continuation after decoding.
            validateEncodedReturnAddresses(encoded, byId, processCallTargets);
            List<ProcessInvocation> invocations = new ArrayList<>(invocationCount);
            Set<ReturnAddress> checkpoints = new HashSet<>();
            for (EncodedInvocation member : encoded) {
                DurableValueSerializer schema = requireSchema(schemas, member.processId());
                ContinuationSnapshot decoded = schema.decode(member.payload());
                ProcessInvocation invocation = structural(() -> new ProcessInvocation(member.invocationId(),
                        member.processId(), decoded, member.returnAddress()));
                invocations.add(invocation);
                collectCallCheckpoints(invocation, schema, checkpoints);
            }
            RunContinuation restored =
                    structural(() -> new RunContinuation(nextInvocationId, invocations, processCallTargets));
            validateCallCheckpoints(restored.invocations(), checkpoints);
            return restored;
        } catch (EOFException truncated) {
            throw new InvalidDurableStateException("Run continuation is truncated", truncated);
        } catch (IllegalStateException unavailable) {
            throw unavailable;
        } catch (IllegalArgumentException invalid) {
            throw invalid;
        } catch (IOException failure) {
            throw new InvalidDurableStateException("Run continuation cannot be decoded", failure);
        } catch (RuntimeException failure) {
            throw new IllegalArgumentException("Run continuation cannot be decoded", failure);
        }
    }

    private static void collectCallCheckpoints(ProcessInvocation invocation, DurableValueSerializer schema,
            Set<ReturnAddress> checkpoints) {
        for (FrontierSnapshot frontier : invocation.continuation().frontiers()) {
            if (schema.isProcessCallCheckpoint(frontier.resumePoint())) {
                checkpoints.add(
                        new ReturnAddress(invocation.invocationId(), frontier.frontierId(),
                                frontier.resumePoint().elementId()));
            }
        }
    }

    private static void validateCallCheckpoints(List<ProcessInvocation> invocations, Set<ReturnAddress> checkpoints) {
        Set<ReturnAddress> children = new HashSet<>();
        for (ProcessInvocation invocation : invocations) {
            if (invocation.returnAddress() != null) {
                children.add(invocation.returnAddress());
            }
        }
        // A child return may temporarily remove its invocation inside one worker turn. Only the
        // persistence boundary requires every retained call checkpoint to keep its active child.
        if (!checkpoints.equals(children)) {
            throw new InvalidDurableStateException(
                    "Each persisted Process call checkpoint must have exactly one active child invocation");
        }
    }

    private static void validateEncodedReturnAddresses(List<EncodedInvocation> invocations,
            Map<Long, EncodedInvocation> byId, Map<ProcessCallSite, UUID> processCallTargets) {
        Set<ReturnAddress> activeCalls = new HashSet<>();
        for (EncodedInvocation invocation : invocations) {
            ReturnAddress address = invocation.returnAddress();
            if (address == null) {
                continue;
            }
            EncodedInvocation parent = byId.get(address.invocationId());
            if (parent == null || parent.invocationId() >= invocation.invocationId()) {
                throw new InvalidDurableStateException("Process return address must target an ancestor invocation");
            }
            UUID expected = processCallTargets.get(new ProcessCallSite(parent.processId(), address.elementId()));
            if (!invocation.processId().equals(expected)) {
                throw new InvalidDurableStateException("Process invocation does not match its exact call target");
            }
            if (!activeCalls.add(address)) {
                throw new InvalidDurableStateException(
                        "Process return address has more than one active child invocation");
            }
        }
    }

    // Only kernel-owned constructors belong here, never runtime loading or application value codecs.
    private static <T> T structural(Supplier<T> constructor) {
        try {
            return constructor.get();
        } catch (IllegalArgumentException invalid) {
            throw new InvalidDurableStateException("Run continuation structure is invalid", invalid);
        }
    }

    private static DurableValueSerializer requireSchema(Function<UUID, DurableValueSerializer> schemas, UUID processId) {
        DurableValueSerializer schema = schemas.apply(processId);
        if (schema == null) {
            throw new IllegalStateException("Stored Process value schema is not loaded: " + processId);
        }
        return schema;
    }

    private record EncodedInvocation(long invocationId, UUID processId, ReturnAddress returnAddress, byte[] payload) {}

    private static void writeUuid(DataOutputStream output, UUID value) throws IOException {
        output.writeLong(value.getMostSignificantBits());
        output.writeLong(value.getLeastSignificantBits());
    }

    private static UUID readUuid(DataInputStream input) throws IOException {
        return new UUID(input.readLong(), input.readLong());
    }

    private static void writeText(DataOutputStream output, String value) throws IOException {
        writeBytes(output, UnicodeText.encodeUtf8(value, "Run continuation text"));
    }

    private static void writeBytes(DataOutputStream output, byte[] value) throws IOException {
        if (value.length == 0) {
            throw new IllegalArgumentException("Run continuation field must not be empty");
        }
        if (value.length > DurableStore.Envelope.MAX_PAYLOAD_BYTES - output.size() - Integer.BYTES) {
            throw new DurableEncodingLimitException("Run continuation exceeds the Durable envelope limit");
        }
        output.writeInt(value.length);
        output.write(value);
    }

    private static String readText(DataInputStream input, int maxCharacters) throws IOException {
        byte[] bytes = readBytes(input, maxCharacters * 4);
        final String value;
        try {
            value = UnicodeText.decodeUtf8(bytes, "Run continuation text");
        } catch (IllegalArgumentException invalid) {
            throw new InvalidDurableStateException(invalid.getMessage(), invalid);
        }
        if (value.isEmpty() || value.codePointCount(0, value.length()) > maxCharacters) {
            throw new InvalidDurableStateException("Run continuation text length is invalid");
        }
        return value;
    }

    private static byte[] readBytes(DataInputStream input, int maxBytes) throws IOException {
        int length = input.readInt();
        if (length <= 0 || length > maxBytes) {
            throw new InvalidDurableStateException("Run continuation field length is invalid");
        }
        byte[] value = input.readNBytes(length);
        if (value.length != length) {
            throw new EOFException("Run continuation field is truncated");
        }
        return value;
    }

    private static int readCount(DataInputStream input, int max) throws IOException {
        return readCount(input, 1, max);
    }

    private static int readNonNegativeCount(DataInputStream input, int max) throws IOException {
        return readCount(input, 0, max);
    }

    private static int readCount(DataInputStream input, int minimum, int max) throws IOException {
        int count = input.readInt();
        if (count < minimum || count > max) {
            throw new InvalidDurableStateException("Run continuation item count is invalid");
        }
        return count;
    }
}
