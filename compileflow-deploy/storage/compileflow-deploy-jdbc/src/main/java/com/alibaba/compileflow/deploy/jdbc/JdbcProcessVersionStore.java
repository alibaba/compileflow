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
package com.alibaba.compileflow.deploy.jdbc;

import com.alibaba.compileflow.common.diagnostics.BestEffortLogging;
import com.alibaba.compileflow.deploy.api.artifact.ProcessCallBinding;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.api.version.PublishedProcessVersion;
import com.alibaba.compileflow.deploy.spi.store.ProcessKey;
import com.alibaba.compileflow.deploy.spi.store.ProcessVersionRecord;
import com.alibaba.compileflow.deploy.spi.store.ProcessVersionStore;
import com.alibaba.compileflow.deploy.spi.store.PublishedVersionPageKey;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessIdentifiers;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.exc.StreamConstraintsException;

/**
 * JDBC authority, accessed through JDBC, for immutable published process
 * versions.
 *
 * @author yusu
 */
final class JdbcProcessVersionStore implements ProcessVersionStore {
    private static final Logger LOGGER = LoggerFactory.getLogger(JdbcProcessVersionStore.class);
    private static final String TABLE = "cf_process_version";
    private static final String COLUMNS =
            "namespace, code, version, model_type, content, digest, call_bindings, metadata, actor, created_at";
    private static final String SELECT_BASE = "SELECT " + COLUMNS + " FROM " + TABLE + " ";
    private static final String SELECT_METADATA =
            "SELECT namespace, code, version, model_type, digest, metadata, actor, created_at FROM " + TABLE + " ";
    private final DataSource dataSource;
    private final JdbcDeployStore.Dialect dialect;

    JdbcProcessVersionStore(DataSource dataSource, JdbcDeployStore.Dialect dialect) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
        this.dialect = Objects.requireNonNull(dialect, "dialect");
    }

    private static boolean sameArtifact(ProcessVersionRecord existing, ProcessVersionRecord candidate) {
        return existing.getArtifactDigest().equals(candidate.getArtifactDigest());
    }

    private static DeploymentException versionConflict(ProcessVersionRecord candidate) {
        return DeploymentException
            .builder(DeploymentErrorCode.VERSION_CONFLICT,
                    "Process version already exists with a different executable artifact")
            .namespace(candidate.getNamespace())
            .code(candidate.getCode())
            .version(candidate.getVersion())
            .build();
    }

    private static String versionFilter(String pattern) {
        return pattern == null ? "" : " AND version LIKE ? ESCAPE '!'";
    }

    private static String versionPrefixPattern(String versionPrefix) {
        if (versionPrefix == null) {
            return null;
        }
        return versionPrefix.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }

    private static DeploymentException jdbcError(String message, Throwable cause) {
        return DeploymentException.of(DeploymentErrorCode.STORAGE_ERROR, message, cause);
    }

    @Override
    public long currentTimeMillis() {
        try (Connection connection = JdbcTransactionExecutor.borrowIdleConnection(dataSource);
                PreparedStatement statement = connection.prepareStatement(dialect.currentTimeMillisSql());
                ResultSet result = statement.executeQuery()) {
            if (!result.next()) {
                throw new SQLException("Database clock query returned no row");
            }
            return result.getLong(1);
        } catch (SQLException failure) {
            throw jdbcError("Failed to read the database clock", failure);
        }
    }

    @Override
    public ProcessVersionRecord save(ProcessVersionRecord record) {
        ProcessVersionRecord candidate = Objects.requireNonNull(record, "record");
        String callBindings = encodeCallBindings(candidate.getCallBindings());
        String metadata = encodeMetadata(candidate.getMetadata());
        try {
            ProcessVersionRecord stored = JdbcTransactionExecutor.execute(dataSource, connection -> insertVersion(connection,
                    candidate, callBindings, metadata));
            BestEffortLogging.run(() -> LOGGER.info("Process version publication persisted"));
            return stored;
        } catch (SQLException | RuntimeException failure) {
            throw JdbcTransactionExecutor.deploymentFailure("Failed to save process version", failure);
        }
    }

    @Override
    public Optional<ProcessVersionRecord> find(String namespace, String code, String version) {
        ProcessRef.Version ref = ProcessRef.version(namespace, code, version);
        try (Connection connection = JdbcTransactionExecutor.borrowIdleConnection(dataSource)) {
            return fetch(connection, ref.namespace(), ref.code(), ref.version());
        } catch (SQLException failure) {
            throw jdbcError("Failed to find process version", failure);
        }
    }

    @Override
    public List<PublishedProcessVersion> list(String namespace, String code, String versionPrefix,
            PublishedVersionPageKey cursor, int limit) {
        if (limit <= 0 || limit > 101) {
            throw new IllegalArgumentException("limit must be between 1 and 101");
        }
        ProcessKey ref = new ProcessKey(namespace, code);
        String pattern = versionPrefixPattern(versionPrefix);
        String sql = SELECT_METADATA + "WHERE namespace = ? AND code = ?" + versionFilter(pattern)
                + (cursor == null ? "" : " AND (created_at < ? OR (created_at = ? AND version < ?))")
                + " ORDER BY created_at DESC, version DESC LIMIT ?";
        try (Connection connection = JdbcTransactionExecutor.borrowIdleConnection(dataSource);
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, ref.namespace());
            statement.setString(2, ref.code());
            int nextIndex = 3;
            if (pattern != null) {
                statement.setString(nextIndex++, pattern);
            }
            if (cursor != null) {
                statement.setLong(nextIndex++, cursor.createdAt());
                statement.setLong(nextIndex++, cursor.createdAt());
                statement.setString(nextIndex++, cursor.version());
            }
            statement.setInt(nextIndex, limit);
            List<PublishedProcessVersion> records = new ArrayList<>();
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    records.add(mapMetadata(result));
                }
            }
            return Collections.unmodifiableList(records);
        } catch (SQLException failure) {
            throw jdbcError("Failed to list process versions", failure);
        }
    }

    @Override
    public List<String> listProcessCodes(String namespace, String codePrefix, String afterCode, int limit) {
        String scope = ProcessIdentifiers.requireNamespace(namespace);
        String prefix = codePrefix == null ? null : ProcessIdentifiers.requireCode(codePrefix);
        String after = afterCode == null ? null : ProcessIdentifiers.requireCode(afterCode);
        if (limit < 1 || limit > 101) {
            throw new IllegalArgumentException("limit must be between 1 and 101");
        }
        String pattern = versionPrefixPattern(prefix);
        String sql = "SELECT DISTINCT code FROM " + TABLE + " WHERE namespace = ?"
                + (pattern == null ? "" : " AND code LIKE ? ESCAPE '!'") + (after == null ? "" : " AND code > ?")
                + " ORDER BY code ASC LIMIT ?";
        try (Connection connection = JdbcTransactionExecutor.borrowIdleConnection(dataSource);
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, scope);
            int next = 2;
            if (pattern != null) {
                statement.setString(next++, pattern);
            }
            if (after != null) {
                statement.setString(next++, after);
            }
            statement.setInt(next, limit);
            List<String> codes = new ArrayList<>();
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    codes.add(result.getString(1));
                }
            }
            return List.copyOf(codes);
        } catch (SQLException failure) {
            throw jdbcError("Failed to list published process codes", failure);
        }
    }

    private ProcessVersionRecord insertVersion(Connection connection, ProcessVersionRecord record, String callBindings,
            String metadata) throws SQLException {
        String sql = "INSERT INTO " + TABLE + " (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        Savepoint savepoint = connection.setSavepoint();
        try {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, record.getNamespace());
                statement.setString(2, record.getCode());
                statement.setString(3, record.getVersion());
                statement.setString(4, record.getModelType().name());
                statement.setString(5, record.getProcessDefinition().content());
                statement.setString(6, record.getArtifactDigest());
                statement.setString(7, callBindings);
                statement.setString(8, metadata);
                statement.setString(9, record.getActor());
                statement.setLong(10, record.getCreatedAt());
                statement.executeUpdate();
            }
            return record;
        } catch (SQLException failure) {
            if (!dialect.isUniqueConstraintViolation(failure)) {
                throw failure;
            }
            connection.rollback(savepoint);
            ProcessVersionRecord stored =
                    fetch(connection, record.getNamespace(), record.getCode(), record.getVersion()).orElse(null);
            if (stored == null) {
                throw failure;
            }
            if (sameArtifact(stored, record)) {
                return stored;
            }
            throw versionConflict(record);
        } finally {
            try {
                connection.releaseSavepoint(savepoint);
            } catch (SQLException ignored) {
                // Some drivers release savepoints implicitly after rollback.
            }
        }
    }

    private Optional<ProcessVersionRecord> fetch(Connection connection, String namespace, String code, String version)
            throws SQLException {
        String sql = SELECT_BASE + "WHERE namespace = ? AND code = ? AND version = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, namespace);
            statement.setString(2, code);
            statement.setString(3, version);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? Optional.of(map(result)) : Optional.empty();
            }
        }
    }

    private PublishedProcessVersion mapMetadata(ResultSet result) throws SQLException {
        return new PublishedProcessVersion(ProcessRef.version(result.getString("namespace"), result.getString("code"),
                        result.getString("version")), ProcessModelType.valueOf(result.getString("model_type")),
                result.getString("digest"), decodeMetadata(result.getString("metadata")), result.getString("actor"),
                Instant.ofEpochMilli(result.getLong("created_at")));
    }

    private ProcessVersionRecord map(ResultSet result) throws SQLException {
        String namespace = result.getString("namespace");
        String code = result.getString("code");
        String version = result.getString("version");
        return ProcessVersionRecord
            .builder()
            .namespace(namespace)
            .code(code)
            .version(version)
            .processDefinition(ProcessDefinition.inline(ProcessModelType.valueOf(result.getString("model_type")), code,
                    result.getString("content")))
            .artifactDigest(result.getString("digest"))
            .callBindings(decodeCallBindings(result.getString("call_bindings")))
            .metadata(decodeMetadata(result.getString("metadata")))
            .actor(result.getString("actor"))
            .createdAt(result.getLong("created_at"))
            .build();
    }

    private String encodeMetadata(Map<String, String> metadata) {
        if (metadata.isEmpty()) {
            return null;
        }
        try {
            return JdbcDeployJson.writeStringMap(metadata);
        } catch (StreamConstraintsException failure) {
            throw DeploymentException.of(DeploymentErrorCode.INVALID_ARGUMENT,
                    "Version metadata exceeds persistence JSON resource limits", failure);
        } catch (Exception failure) {
            throw jdbcError("Failed to encode version metadata", failure);
        }
    }

    private Map<String, String> decodeMetadata(String json) {
        if (json == null) {
            return Collections.emptyMap();
        }
        try {
            return JdbcDeployJson.readStringMap(json);
        } catch (Exception failure) {
            throw jdbcError("Failed to decode version metadata", failure);
        }
    }

    private String encodeCallBindings(List<ProcessCallBinding> bindings) {
        List<Map<String, String>> payload = bindings
            .stream()
            .map(binding -> Map.of("callSiteId", binding.callSiteId(), "code", binding.code(), "namespace",
                    binding.target().namespace(), "version", binding.target().version()))
            .toList();
        try {
            return JdbcDeployJson.writeStringMapList(payload);
        } catch (StreamConstraintsException failure) {
            throw DeploymentException.of(DeploymentErrorCode.INVALID_ARGUMENT,
                    "Process call bindings exceed persistence JSON resource limits", failure);
        } catch (Exception failure) {
            throw jdbcError("Failed to encode Process call bindings", failure);
        }
    }

    private List<ProcessCallBinding> decodeCallBindings(String json) {
        try {
            List<Map<String, String>> values = JdbcDeployJson.readStringMapList(json);
            return values.stream().map(value -> {
                if (!value.keySet().equals(Set.of("callSiteId", "namespace", "code", "version"))) {
                    throw new IllegalArgumentException(
                            "Stored call binding must contain exactly its four identity fields");
                }
                return new ProcessCallBinding(value.get("callSiteId"),
                        ProcessRef.version(value.get("namespace"), value.get("code"), value.get("version")));
            }).toList();
        } catch (Exception failure) {
            throw jdbcError("Failed to decode Process call bindings", failure);
        }
    }
}
