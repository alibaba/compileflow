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

import com.alibaba.compileflow.durable.runtime.kernel.InvalidDurableStateException;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.runtime.mapping.DurableValueMappings;
import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierId;
import com.alibaba.compileflow.durable.runtime.kernel.RunContinuation;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntime;
import com.alibaba.compileflow.durable.runtime.program.DurableCompilerTestSupport;
import com.alibaba.compileflow.durable.runtime.program.DurableJavaProgramCompiler;
import com.alibaba.compileflow.durable.runtime.program.DurableInterpretedProgramCompiler;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.ProcessDefinitionDigest;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class RunContinuationCodecTest {
    @Test
    void readsAndRewritesTheFixedV1PersistedContinuation() {
        UUID rootId = UUID.fromString("11111111-1111-8111-8111-111111111111");
        UUID childId = UUID.fromString("22222222-2222-8222-8222-222222222222");
        DurableProcessRuntime root = loadPayloadProgram("codec.fixture.root", "codec.fixture.child",
                DurableValueSerializer.Limits.defaults(), rootId);
        DurableProcessRuntime child =
                loadPayloadProgram("codec.fixture.child", null, DurableValueSerializer.Limits.defaults(), childId);
        Map<UUID, DurableProcessRuntime> programs = Map.of(rootId, root, childId, child);
        // Independently assembled CFD/1 + CFRC/1 bytes: big-endian fields, fixed UUIDs,
        // one call binding, two invocations and canonical JSON members with explicit fork tables.
        byte[] stored = HexFormat
            .of()
            .parseHex(
                    "43464401434652430000000100000001111111111111811181111111111111110000000463616c6c2222222222228222"
                    + "822222222222222200000000000000020000000200000000000000001111111111118111811111111111111100000000"
                    + "aa7b22666f726b73223a5b5d2c2266726f6e7469657273223a5b7b226272616e63686573223a5b5d2c226964223a2272"
                    + "6f6f74222c226d756c7469496e7374616e6365223a6e756c6c2c22726573756d65456c656d656e74223a2263616c6c22"
                    + "2c22726573756d654b696e64223a2241465445525f454c454d454e54222c2273636f706573223a5b5d2c227661726961"
                    + "626c6573223a7b227061796c6f6164223a22726f6f74227d7d5d7d000000000000000122222222222282228222222222"
                    + "22222201000000000000000000000004726f6f740000000463616c6c000000a17b22666f726b73223a5b5d2c2266726f"
                    + "6e7469657273223a5b7b226272616e63686573223a5b5d2c226964223a22726f6f74222c226d756c7469496e7374616e"
                    + "6365223a6e756c6c2c22726573756d65456c656d656e74223a6e756c6c2c22726573756d654b696e64223a2253544152"
                    + "54222c2273636f706573223a5b5d2c227661726961626c6573223a7b227061796c6f6164223a226368696c64227d7d5d"
                    + "7d");
        DurableStore.Envelope retained = DurableStore.Envelope.fromStoredBytes(stored);
        RunContinuationCodec codec = new RunContinuationCodec();

        RunContinuation decoded = codec.decode(retained.payload(), rootId, id -> programs.get(id).valueSerializer());

        RunContinuation expected = new RunContinuation(2,
                List.of(new RunContinuation.ProcessInvocation(0, rootId,
                                ContinuationSnapshot.afterElement("call", Map.of("payload", "root"), List.of()), null),
                        new RunContinuation.ProcessInvocation(1, childId,
                                ContinuationSnapshot.start(Map.of("payload", "child")),
                                new RunContinuation.ReturnAddress(0, FrontierId.ROOT, "call"))),
                Map.of(new RunContinuation.ProcessCallSite(rootId, "call"), childId));
        assertThat(decoded).isEqualTo(expected);
        assertThat(new DurableStore.Envelope(codec.encode(decoded, id -> programs.get(id).valueSerializer())).bytes())
            .containsExactly(stored);
        List<UUID> resolved = new ArrayList<>();
        assertThat(codec.decode(retained.payload(), rootId, processId -> {
            resolved.add(processId);
            return programs.get(processId).valueSerializer();
        })).isEqualTo(expected);
        assertThat(resolved).containsExactly(rootId, childId);
    }

    @Test
    void preservesInvocationOrderWhenTheRootIsNotFirst() {
        UUID rootId = UUID.fromString("11111111-1111-8111-8111-111111111111");
        UUID childId = UUID.fromString("22222222-2222-8222-8222-222222222222");
        DurableProcessRuntime root = loadPayloadProgram("codec.order.root", "codec.order.child",
                DurableValueSerializer.Limits.defaults(), rootId);
        DurableProcessRuntime child =
                loadPayloadProgram("codec.order.child", null, DurableValueSerializer.Limits.defaults(), childId);
        Map<UUID, DurableProcessRuntime> programs = Map.of(rootId, root, childId, child);
        RunContinuation continuation = new RunContinuation(2,
                List.of(new RunContinuation.ProcessInvocation(1, childId,
                                ContinuationSnapshot.start(Map.of("payload", "child")),
                                new RunContinuation.ReturnAddress(0, FrontierId.ROOT, "call")),
                        new RunContinuation.ProcessInvocation(0, rootId,
                                ContinuationSnapshot.afterElement("call", Map.of("payload", "root"), List.of()), null)),
                Map.of(new RunContinuation.ProcessCallSite(rootId, "call"), childId));
        RunContinuationCodec codec = new RunContinuationCodec();
        byte[] encoded = codec.encode(continuation, id -> programs.get(id).valueSerializer());
        RunContinuation decoded = codec.decode(encoded, rootId, id -> programs.get(id).valueSerializer());
        assertThat(decoded).isEqualTo(continuation);
        assertThat(decoded.invocations()).extracting(RunContinuation.ProcessInvocation::invocationId).containsExactly(1L,
                0L);
        assertThat(decoded.requireInvocation(0).processId()).isEqualTo(rootId);
        assertThat(codec.encode(decoded, id -> programs.get(id).valueSerializer())).containsExactly(encoded);
        assertThatThrownBy(() -> codec.decode(encoded, childId, id -> {
            throw new AssertionError("The root must be checked even when a child is first");
        }))
            .isInstanceOf(InvalidDurableStateException.class)
            .hasMessageContaining("root does not match");
    }

    @Test
    void rejectsNonCanonicalReturnAddressPresenceMarkers() {
        DurableProcessRuntime root =
                loadPayloadProgram("codec.marker.root", "codec.marker.child", DurableValueSerializer.Limits.defaults());
        DurableProcessRuntime child =
                loadPayloadProgram("codec.marker.child", null, DurableValueSerializer.Limits.defaults());
        Map<UUID, DurableProcessRuntime> programs = Map.of(root.processId(), root, child.processId(), child);
        RunContinuation continuation = new RunContinuation(2,
                List.of(new RunContinuation.ProcessInvocation(1, child.processId(),
                                ContinuationSnapshot.start(Map.of("payload", "child")),
                                new RunContinuation.ReturnAddress(0, FrontierId.ROOT, "call")),
                        new RunContinuation.ProcessInvocation(0, root.processId(),
                                ContinuationSnapshot.afterElement("call", Map.of("payload", "root"), List.of()), null)),
                Map.of(new RunContinuation.ProcessCallSite(root.processId(), "call"), child.processId()));
        RunContinuationCodec codec = new RunContinuationCodec();
        byte[] encoded = codec.encode(continuation, id -> programs.get(id).valueSerializer());
        // Header, one call binding ("call"), next invocation ID, count, and first invocation identity.
        int markerOffset = Integer.BYTES * 5 + Long.BYTES * 8 + "call".length();
        assertThat(encoded[markerOffset]).isEqualTo((byte) 1);
        for (int invalid : List.of(2, 127, 255)) {
            byte[] corrupt = encoded.clone();
            corrupt[markerOffset] = (byte) invalid;
            assertThatThrownBy(() -> codec.decode(corrupt, root.processId(), id -> programs.get(id).valueSerializer()))
                .isInstanceOf(InvalidDurableStateException.class)
                .hasMessage("Run continuation return address marker is invalid");
        }
    }

    @Test
    void rejectsBrokenCallOwnershipBeforeResolvingAnyValueSchema() {
        DurableProcessRuntime root =
                loadPayloadProgram("codec.owner.root", "codec.owner.child", DurableValueSerializer.Limits.defaults());
        DurableProcessRuntime child =
                loadPayloadProgram("codec.owner.child", null, DurableValueSerializer.Limits.defaults());
        Map<UUID, DurableProcessRuntime> programs = Map.of(root.processId(), root, child.processId(), child);
        RunContinuation continuation = new RunContinuation(2,
                List.of(new RunContinuation.ProcessInvocation(1, child.processId(),
                                ContinuationSnapshot.start(Map.of("payload", "child")),
                                new RunContinuation.ReturnAddress(0, FrontierId.ROOT, "call")),
                        new RunContinuation.ProcessInvocation(0, root.processId(),
                                ContinuationSnapshot.afterElement("call", Map.of("payload", "root"), List.of()), null)),
                Map.of(new RunContinuation.ProcessCallSite(root.processId(), "call"), child.processId()));
        RunContinuationCodec codec = new RunContinuationCodec();
        byte[] encoded = codec.encode(continuation, id -> programs.get(id).valueSerializer());
        int markerOffset = Integer.BYTES * 5 + Long.BYTES * 8 + "call".length();
        assertThat(encoded[markerOffset]).isEqualTo((byte) 1);
        byte[] wrongParent = encoded.clone();
        ByteBuffer.wrap(wrongParent).putLong(markerOffset + 1, 1L);
        assertThatThrownBy(() -> codec.decode(wrongParent, root.processId(), id -> {
            throw new AssertionError("Invalid ancestry must not resolve schemas");
        }))
            .isInstanceOf(InvalidDurableStateException.class)
            .hasMessageContaining("ancestor invocation");

        byte[] wrongTarget = encoded.clone();
        ByteBuffer
            .wrap(wrongTarget)
            .putLong(markerOffset - Long.BYTES * 2, root.processId().getMostSignificantBits())
            .putLong(markerOffset - Long.BYTES, root.processId().getLeastSignificantBits());
        assertThatThrownBy(() -> codec.decode(wrongTarget, root.processId(), id -> {
            throw new AssertionError("Invalid call binding must not resolve schemas");
        }))
            .isInstanceOf(InvalidDurableStateException.class)
            .hasMessageContaining("exact call target");
    }

    @ParameterizedTest
    @CsvSource({"1,false", "1,true", "2,false", "2,true"})
    void rejectsMissingActiveChildAtThePersistenceBoundary(int depth, boolean encoding) {
        Map<UUID, DurableProcessRuntime> programs = new LinkedHashMap<>();
        Map<RunContinuation.ProcessCallSite, UUID> targets = new LinkedHashMap<>();
        List<UUID> ids = new ArrayList<>();
        for (int index = 0; index <= depth; index++) {
            String code = "codec.missing.child." + index;
            String called = index == depth ? null : "codec.missing.child." + (index + 1);
            DurableProcessRuntime program = loadPayloadProgram(code, called, DurableValueSerializer.Limits.defaults());
            programs.put(program.processId(), program);
            ids.add(program.processId());
        }
        for (int index = 0; index < depth; index++) {
            targets.put(new RunContinuation.ProcessCallSite(ids.get(index), "call"), ids.get(index + 1));
        }
        RunContinuation complete = RunContinuation.start(ids.get(0),
                ContinuationSnapshot.afterElement("call", Map.of("payload", "root"), List.of()), targets);
        for (int index = 1; index <= depth; index++) {
            ContinuationSnapshot child = index == depth
                    ? ContinuationSnapshot.start(Map.of("payload", "child"))
                    : ContinuationSnapshot.afterElement("call", Map.of("payload", "parent"), List.of());
            complete = complete.call(complete.requireInvocation(index - 1), ids.get(index), child, FrontierId.ROOT,
                    "call");
        }
        RunContinuationCodec codec = new RunContinuationCodec();
        byte[] encoded = codec.encode(complete, id -> programs.get(id).valueSerializer());
        assertThat(codec.decode(encoded, ids.get(0), id -> programs.get(id).valueSerializer())).isEqualTo(complete);
        // Child return temporarily removes the invocation before consuming its in-memory result.
        // That intermediate object is valid, but must never be persisted as an orphaned call.
        RunContinuation missing = complete.remove(depth);
        if (encoding) {
            assertThatThrownBy(() -> codec.encode(missing, id -> programs.get(id).valueSerializer()))
                .isInstanceOf(InvalidDurableStateException.class)
                .hasMessageContaining("active child");
        } else {
            byte[] damaged = withoutLastInvocation(encoded);
            assertThatThrownBy(() -> codec.decode(damaged, ids.get(0), id -> programs.get(id).valueSerializer()))
                .isInstanceOf(InvalidDurableStateException.class)
                .hasMessageContaining("active child");
        }
    }

    private static byte[] withoutLastInvocation(byte[] source) {
        ByteBuffer buffer = ByteBuffer.wrap(source);
        buffer.position(Integer.BYTES * 2);
        int bindingCount = buffer.getInt();
        for (int index = 0; index < bindingCount; index++) {
            buffer.position(buffer.position() + Long.BYTES * 2);
            skipEncodedField(buffer);
            buffer.position(buffer.position() + Long.BYTES * 2);
        }
        buffer.getLong();
        int countOffset = buffer.position();
        int count = buffer.getInt();
        int lastOffset = -1;
        for (int index = 0; index < count; index++) {
            lastOffset = buffer.position();
            buffer.position(buffer.position() + Long.BYTES * 3);
            if (buffer.get() == 1) {
                buffer.getLong();
                skipEncodedField(buffer);
                skipEncodedField(buffer);
            }
            skipEncodedField(buffer);
        }
        assertThat(buffer.hasRemaining()).isFalse();
        byte[] damaged = java.util.Arrays.copyOf(source, lastOffset);
        ByteBuffer.wrap(damaged).putInt(countOffset, count - 1);
        return damaged;
    }

    private static void skipEncodedField(ByteBuffer buffer) {
        int length = buffer.getInt();
        buffer.position(buffer.position() + length);
    }

    @Test
    void rejectsAnEmptyRootMemberBeforeWritingAnInvalidContinuation() {
        assertThatThrownBy(() -> new RunContinuationCodec().encodeStart(UUID.randomUUID(), Map.of(), new byte[0]))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("field must not be empty");
    }

    @Test
    void roundTripsTheCurrentExactProcessGraph() {
        DurableProcessRuntime program = loadProgram();
        RunContinuation continuation = RunContinuation.start(program.processId(), ContinuationSnapshot.start(Map.of()),
                Map.of(new RunContinuation.ProcessCallSite(program.processId(), "payment"), program.processId()));
        RunContinuationCodec codec = new RunContinuationCodec();

        byte[] encoded = codec.encode(continuation, processId -> program.valueSerializer());
        RunContinuation decoded = codec.decode(encoded, program.processId(), processId -> program.valueSerializer());

        assertThat(decoded).isEqualTo(continuation);
    }

    @Test
    void rejectsAnUnknownFormatVersion() {
        DurableProcessRuntime program = loadProgram();
        RunContinuation continuation =
                RunContinuation.start(program.processId(), ContinuationSnapshot.start(Map.of()), Map.of());
        byte[] encoded = new RunContinuationCodec().encode(continuation, processId -> program.valueSerializer());
        ByteBuffer.wrap(encoded).putInt(Integer.BYTES, 2);

        assertThatThrownBy(() -> new RunContinuationCodec()
            .decode(encoded, program.processId(), processId -> program.valueSerializer()))
            .isInstanceOf(InvalidDurableStateException.class)
            .hasMessage("Run continuation format is unsupported");
    }

    @Test
    void rejectsMalformedUtf8Text() {
        DurableProcessRuntime program = loadProgram();
        RunContinuation continuation = RunContinuation.start(program.processId(), ContinuationSnapshot.start(Map.of()),
                Map.of(new RunContinuation.ProcessCallSite(program.processId(), "payment"), program.processId()));
        byte[] encoded = new RunContinuationCodec().encode(continuation, processId -> program.valueSerializer());
        int callSiteIdOffset = Integer.BYTES * 3 + Long.BYTES * 2 + Integer.BYTES;
        encoded[callSiteIdOffset] = (byte) 0xc3;
        encoded[callSiteIdOffset + 1] = 0x28;

        assertThatThrownBy(() -> new RunContinuationCodec()
            .decode(encoded, program.processId(), processId -> program.valueSerializer()))
            .isInstanceOf(InvalidDurableStateException.class)
            .hasMessage("Run continuation text must be valid UTF-8");
    }

    @Test
    void classifiesInvalidInvocationAndCallSiteIdentitiesAsStructuralFaults() {
        DurableProcessRuntime program = loadProgram();
        RunContinuationCodec codec = new RunContinuationCodec();
        byte[] invocation = codec.encode(RunContinuation.start(program.processId(), ContinuationSnapshot.start(Map.of()),
                Map.of()), id -> program.valueSerializer());
        int invocationIdOffset = Integer.BYTES * 4 + Long.BYTES;
        ByteBuffer.wrap(invocation).putLong(invocationIdOffset, -1L);
        assertThatThrownBy(() -> codec.decode(invocation, program.processId(), id -> program.valueSerializer()))
            .isInstanceOf(InvalidDurableStateException.class);

        byte[] callSite = codec.encode(RunContinuation.start(program.processId(), ContinuationSnapshot.start(Map.of()),
                Map.of(new RunContinuation.ProcessCallSite(program.processId(), "payment"), program.processId())), id -> program.valueSerializer());
        int callSiteIdOffset = Integer.BYTES * 3 + Long.BYTES * 2 + Integer.BYTES;
        callSite[callSiteIdOffset] = ' ';
        assertThatThrownBy(() -> codec.decode(callSite, program.processId(), id -> program.valueSerializer()))
            .isInstanceOf(InvalidDurableStateException.class);
    }

    @Test
    void decodingRetainsInactiveBindingsWithoutPreparingTheirRuntimes() {
        DurableProcessRuntime program = loadProgram();
        UUID inactive = UUID.randomUUID();
        RunContinuation original = RunContinuation.start(program.processId(), ContinuationSnapshot.start(Map.of()),
                Map.of(new RunContinuation.ProcessCallSite(program.processId(), "payment"), inactive));
        RunContinuationCodec codec = new RunContinuationCodec();
        byte[] encoded = codec.encode(original, id -> program.valueSerializer());
        List<UUID> loaded = new ArrayList<>();
        assertThat(codec.decode(encoded, program.processId(), id -> {
            loaded.add(id);
            return program.valueSerializer();
        })).isEqualTo(original);
        assertThat(loaded).containsExactly(program.processId());
    }

    @Test
    void rejectsMismatchedRootBeforeResolvingAnySchema() {
        DurableProcessRuntime program = loadProgram();
        UUID missing = UUID.randomUUID();
        RunContinuation original =
                RunContinuation.start(program.processId(), ContinuationSnapshot.start(Map.of()), Map.of());
        RunContinuationCodec codec = new RunContinuationCodec();
        byte[] encoded = codec.encode(original, id -> program.valueSerializer());
        int rootProcessOffset = Integer.BYTES * 4 + Long.BYTES * 2;
        ByteBuffer
            .wrap(encoded)
            .putLong(rootProcessOffset, missing.getMostSignificantBits())
            .putLong(rootProcessOffset + Long.BYTES, missing.getLeastSignificantBits());
        assertThatThrownBy(() -> codec.decode(encoded, program.processId(), id -> {
            throw new AssertionError("A mismatched root must not resolve schemas");
        }))
            .isInstanceOf(InvalidDurableStateException.class)
            .hasMessageContaining("root does not match");
    }

    @Test
    void acceptsTheExactEnvelopeLimitIncludingMetadataAndRejectsOneByteMore() {
        int maxBytes = DurableStore.Envelope.MAX_PAYLOAD_BYTES;
        DurableProcessRuntime program = loadPayloadProgram("codec.boundary", null,
                new DurableValueSerializer.Limits(maxBytes, 64, 200_000, 100_000, maxBytes, 512, 1_000));
        RunContinuationCodec codec = new RunContinuationCodec();
        byte[] emptyMember = program.valueSerializer().encode(ContinuationSnapshot.start(Map.of("payload", "")));
        int envelopeOverhead = codec.encodeStart(program.processId(), Map.of(), emptyMember).length;
        String payload = "x".repeat(maxBytes - envelopeOverhead);
        ContinuationSnapshot snapshot = ContinuationSnapshot.start(Map.of("payload", payload));
        RunContinuation continuation = RunContinuation.start(program.processId(), snapshot, Map.of());

        byte[] encoded = codec.encode(continuation, id -> program.valueSerializer());

        assertThat(encoded).hasSize(maxBytes);
        assertThat(new DurableStore.Envelope(encoded).bytes()).hasSize(DurableStore.MAX_ENVELOPE_BYTES);
        assertThat(encoded)
            .isEqualTo(codec.encodeStart(program.processId(), Map.of(), program.valueSerializer().encode(snapshot)));
        assertThat(codec.decode(encoded, program.processId(), id -> program.valueSerializer())).isEqualTo(continuation);
        RunContinuation oversized = RunContinuation.start(program.processId(),
                ContinuationSnapshot.start(Map.of("payload", payload + "x")), Map.of());
        assertThatThrownBy(() -> codec.encode(oversized, id -> program.valueSerializer()))
            .isInstanceOf(DurableEncodingLimitException.class)
            .hasMessage("Run continuation exceeds the Durable envelope limit");
    }

    @Test
    void stopsResolvingInvocationsAsSoonAsTheirCombinedEnvelopeExceedsTheLimit() {
        int memberCount = 32;
        Map<UUID, DurableProcessRuntime> programs = new LinkedHashMap<>();
        Map<RunContinuation.ProcessCallSite, UUID> targets = new LinkedHashMap<>();
        List<UUID> ids = new ArrayList<>();
        for (int index = 0; index < memberCount; index++) {
            String calledCode = index + 1 < memberCount ? "codec.member" + (index + 1) : null;
            DurableProcessRuntime program =
                    loadPayloadProgram("codec.member" + index, calledCode, DurableValueSerializer.Limits.defaults());
            programs.put(program.processId(), program);
            ids.add(program.processId());
        }
        for (int index = 0; index + 1 < memberCount; index++) {
            targets.put(new RunContinuation.ProcessCallSite(ids.get(index), "call"), ids.get(index + 1));
        }
        Map<String, Object> state = Map.of("payload", "x".repeat(200 * 1024));
        RunContinuation continuation =
                RunContinuation.start(ids.get(0), ContinuationSnapshot.afterElement("call", state, List.of()), targets);
        for (int index = 1; index < memberCount; index++) {
            ContinuationSnapshot next = index + 1 < memberCount
                    ? ContinuationSnapshot.afterElement("call", state, List.of())
                    : ContinuationSnapshot.start(state);
            continuation = continuation.call(continuation.requireInvocation(index - 1), ids.get(index), next,
                    FrontierId.ROOT, "call");
        }
        for (RunContinuation.ProcessInvocation invocation : continuation.invocations()) {
            DurableValueSerializer serializer = programs.get(invocation.processId()).valueSerializer();
            assertThat(serializer.decode(serializer.encode(invocation.continuation()))).isEqualTo(invocation.continuation());
        }
        RunContinuation oversized = continuation;
        List<UUID> loaded = new ArrayList<>();

        assertThatThrownBy(() -> new RunContinuationCodec().encode(oversized, id -> {
            loaded.add(id);
            return programs.get(id).valueSerializer();
        }))
            .isInstanceOf(DurableEncodingLimitException.class)
            .hasMessage("Run continuation exceeds the Durable envelope limit");

        assertThat(loaded).containsExactlyElementsOf(ids.subList(0, 21));
    }

    @Test
    void rejectsInvalidEnvelopeLengthsWithoutResolvingPrograms() {
        RunContinuationCodec codec = new RunContinuationCodec();
        for (byte[] source : List.of(new byte[0], new byte[DurableStore.Envelope.MAX_PAYLOAD_BYTES + 1])) {
            assertThatThrownBy(() -> codec.decode(source, UUID.randomUUID(), id -> {
                throw new AssertionError("Invalid envelopes must not resolve runtimes");
            }))
                .isInstanceOf(InvalidDurableStateException.class)
                .hasMessage("Run continuation byte length is invalid");
        }
    }

    private DurableProcessRuntime loadPayloadProgram(String code, String calledCode,
            DurableValueSerializer.Limits limits) {
        return loadPayloadProgram(code, calledCode, limits, null);
    }

    private DurableProcessRuntime loadPayloadProgram(String code, String calledCode,
            DurableValueSerializer.Limits limits, UUID fixedProcessId) {
        String call = calledCode == null
                ? ""
                : """
            <bpmCall id="call" code="%s" version="v1" g="50,0,32,32"><transition to="end"/></bpmCall>
            """
            .formatted(calledCode);
        byte[] definition = ("""
            <bpm code="%s">
              <var name="payload" dataType="java.lang.String" inOutType="param"/>
              <start id="start" g="0,0,32,32"><transition to="%s"/></start>
              %s
              <end id="end" g="100,0,32,32"/>
            </bpm>
            """)
            .formatted(code, calledCode == null ? "end" : "call", call)
            .getBytes(StandardCharsets.UTF_8);
        var model = TbbpmXmlParser.getInstance().parse(FlowSource.of(code, definition));
        var machinePlan = DurableCompilerTestSupport.lower(model);
        ClassLoader loader = getClass().getClassLoader();
        var program =
                new DurableInterpretedProgramCompiler(JavaDiagnosticsConfig.defaults()).compile(machinePlan, loader);
        String digest = ProcessDefinitionDigest.compute(ProcessModelType.TBBPM, code, definition);
        UUID processId = fixedProcessId == null
                ? UUID.nameUUIDFromBytes((code + digest).getBytes(StandardCharsets.UTF_8))
                : fixedProcessId;
        return new DurableProcessRuntime(processId, code, ProcessModelType.TBBPM, digest, machinePlan, program,
                new DurableValueSerializer(machinePlan, limits, loader), Map.of(),
                DurableValueMappings.compile(machinePlan, loader, JavaDiagnosticsConfig.defaults()));
    }

    private DurableProcessRuntime loadProgram() {
        String code = "codec.continuation";
        byte[] definition = ("""
            <bpm code="%s">
              <start id="start" g="0,0,32,32"><transition to="end"/></start>
              <end id="end" g="100,0,32,32"/>
            </bpm>
            """)
            .formatted(code)
            .getBytes(StandardCharsets.UTF_8);
        var model = TbbpmXmlParser.getInstance().parse(FlowSource.of(code, definition));
        var machinePlan = DurableCompilerTestSupport.lower(model);
        var program = new DurableJavaProgramCompiler(JavaDiagnosticsConfig.defaults())
            .compile(machinePlan, getClass().getClassLoader());
        String digest = ProcessDefinitionDigest.compute(ProcessModelType.TBBPM, code, definition);
        UUID processId = UUID.nameUUIDFromBytes((code + digest).getBytes(StandardCharsets.UTF_8));
        return new DurableProcessRuntime(processId, code, ProcessModelType.TBBPM, digest, machinePlan, program,
                new DurableValueSerializer(machinePlan), Map.of(),
                DurableValueMappings.compile(machinePlan, Thread.currentThread().getContextClassLoader(),
                        JavaDiagnosticsConfig.defaults()));
    }
}
