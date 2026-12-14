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
package com.alibaba.compileflow.deploy.api.error;

import com.alibaba.compileflow.engine.ProcessIdentifiers;
import com.alibaba.compileflow.engine.ProcessRef;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Structured deployment failure with a bounded error code and optional process context.
 *
 * <p>Namespace, code, version and Alias context fields are trimmed with {@link String#trim()}.
 * Empty results become {@code null}. These fields have no length limit. Publication call details
 * preserve validated identifiers. Callers must choose safe diagnostic values for transport and
 * logging. Exception messages and causes are local diagnostics.</p>
 *
 * @author yusu
 */
public final class DeploymentException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    /**
     * Stable bounded failure category.
     *
     * @serial stable bounded failure category
     */
    private final DeploymentErrorCode errorCode;
    private final CommitOutcome commitOutcome;
    /**
     * Optional process namespace context.
     *
     * @serial optional process namespace context
     */
    private final String namespace;
    /**
     * Optional process code context.
     *
     * @serial optional process code context
     */
    private final String code;
    /**
     * Optional immutable process version context.
     *
     * @serial optional immutable process version context
     */
    private final String version;
    /**
     * Optional published Alias context.
     *
     * @serial optional published Alias context
     */
    private final String alias;
    /**
     * Identifier of the direct Process call that failed.
     *
     * @serial exact direct call site, if available
     */
    private final String callSiteId;
    /**
     * Process code of the missing dependency.
     *
     * @serial missing child code in the caller namespace, if available
     */
    private final String dependencyCode;
    /**
     * Immutable version of the missing dependency.
     *
     * @serial missing child version in the caller namespace, if available
     */
    private final String dependencyVersion;

    private DeploymentException(DeploymentErrorCode errorCode, String message, Throwable cause, String namespace,
            String code, String version, String alias) {
        this(errorCode, message, cause, namespace, code, version, alias, CommitOutcome.UNKNOWN, null, null);
    }

    private DeploymentException(DeploymentErrorCode errorCode, String message, Throwable cause, String namespace,
            String code, String version, String alias, CommitOutcome commitOutcome, String callSiteId,
            ProcessRef.Version dependency) {
        super(message, cause);
        this.commitOutcome = Objects.requireNonNull(commitOutcome, "commitOutcome");
        this.errorCode = Objects.requireNonNull(errorCode, "errorCode");
        this.namespace = trimToNull(namespace);
        this.code = trimToNull(code);
        this.version = trimToNull(version);
        this.alias = trimToNull(alias);
        this.callSiteId = callSiteId;
        this.dependencyCode = dependency == null ? null : dependency.code();
        this.dependencyVersion = dependency == null ? null : dependency.version();
    }

    /**
     * Knowledge of the authoritative mutation attempted by the current service call.
     * This does not describe runtime convergence or prove that an earlier attempt did not commit.
     */
    public enum CommitOutcome {
        /**
         * This call did not commit an authoritative mutation.
         */
        NOT_COMMITTED,
        /**
         * The requested authoritative state was observed as committed.
         */
        COMMITTED,
        /**
         * Commit cannot be established, or no mutation was requested.
         */
        UNKNOWN
    }

    /**
     * Returns the authoritative commit knowledge, independent of the failure category.
     *
     * @return commit outcome; never infer rollback from UNKNOWN
     */
    public CommitOutcome getCommitOutcome() {
        return commitOutcome;
    }

    /**
     * Returns a failure with commit knowledge established at the current operation boundary.
     * Preserves the original diagnostic, cause, and stack trace.
     *
     * @param outcome authoritative commit knowledge
     * @return failure carrying the specified outcome
     */
    public DeploymentException withCommitOutcome(CommitOutcome outcome) {
        Objects.requireNonNull(outcome, "outcome");
        if (commitOutcome == outcome) {
            return this;
        }
        return copy(outcome, callSiteId, getDependency());
    }

    /**
     * Returns a publication failure located at a declared call in the submitted definition.
     *
     * @param siteId direct call site on the caller
     * @param dependency missing exact target for DEPENDENCY_NOT_FOUND, or {@code null} for
     *                   INVALID_ARGUMENT when the call did not declare an exact Version
     * @return a copy preserving commit knowledge and the original diagnostic
     */
    public DeploymentException withCallSite(String siteId, ProcessRef.Version dependency) {
        boolean unversioned = errorCode == DeploymentErrorCode.INVALID_ARGUMENT && dependency == null;
        boolean missing = errorCode == DeploymentErrorCode.DEPENDENCY_NOT_FOUND && dependency != null
                && dependency.namespace().equals(namespace);
        if (!unversioned && !missing) {
            throw new IllegalArgumentException("Call site does not match the publication failure");
        }
        return copy(commitOutcome, ProcessIdentifiers.requireNodeId(siteId), dependency);
    }

    private DeploymentException copy(CommitOutcome outcome, String siteId, ProcessRef.Version dependency) {
        DeploymentException failure = new DeploymentException(errorCode, getMessage(), getCause(), namespace, code,
                version, alias, outcome, siteId, dependency);
        failure.setStackTrace(getStackTrace());
        for (Throwable suppressed : getSuppressed()) {
            failure.addSuppressed(suppressed);
        }
        return failure;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * Creates a deployment failure without process context.
     *
     * @param errorCode stable failure category
     * @param message   human-readable diagnostic message
     * @return the constructed exception
     */
    public static DeploymentException of(DeploymentErrorCode errorCode, String message) {
        return new DeploymentException(errorCode, message, null, null, null, null, null);
    }

    /**
     * Creates a deployment failure without process context.
     *
     * @param errorCode stable failure category
     * @param message   human-readable diagnostic message
     * @param cause     underlying failure
     * @return the constructed exception
     */
    public static DeploymentException of(DeploymentErrorCode errorCode, String message, Throwable cause) {
        return new DeploymentException(errorCode, message, cause, null, null, null, null);
    }

    /**
     * Creates a deployment failure for an immutable process version.
     *
     * @param errorCode stable failure category
     * @param message   human-readable diagnostic message
     * @param ref       version identity, or {@code null} when unavailable
     * @return the constructed exception
     */
    public static DeploymentException fromRef(DeploymentErrorCode errorCode, String message, ProcessRef.Version ref) {
        if (ref == null) {
            return of(errorCode, message);
        }
        return new DeploymentException(errorCode, message, null, ref.namespace(), ref.code(), ref.version(), null);
    }

    /**
     * Creates a deployment failure for an immutable process version.
     *
     * @param errorCode stable failure category
     * @param message   human-readable diagnostic message
     * @param ref       version identity, or {@code null} when unavailable
     * @param cause     underlying failure
     * @return the constructed exception
     */
    public static DeploymentException fromRef(DeploymentErrorCode errorCode, String message, ProcessRef.Version ref,
            Throwable cause) {
        if (ref == null) {
            return of(errorCode, message, cause);
        }
        return new DeploymentException(errorCode, message, cause, ref.namespace(), ref.code(), ref.version(), null);
    }

    /**
     * Starts a builder for a failure with optional context fields.
     *
     * @param errorCode stable failure category
     * @param message   human-readable diagnostic message
     * @return a new exception builder
     */
    public static Builder builder(DeploymentErrorCode errorCode, String message) {
        return new Builder(errorCode, message, null);
    }

    /**
     * Starts a builder for a failure with optional context fields.
     *
     * @param errorCode stable failure category
     * @param message   human-readable diagnostic message
     * @param cause     underlying failure
     * @return a new exception builder
     */
    public static Builder builder(DeploymentErrorCode errorCode, String message, Throwable cause) {
        return new Builder(errorCode, message, cause);
    }

    /**
     * Returns the stable failure category.
     *
     * @return non-null error code
     */
    public DeploymentErrorCode getErrorCode() {
        return errorCode;
    }

    /**
     * Returns the process namespace context.
     *
     * @return namespace, or {@code null}
     */
    public String getNamespace() {
        return namespace;
    }

    /**
     * Returns the process code context.
     *
     * @return process code, or {@code null}
     */
    public String getCode() {
        return code;
    }

    /**
     * Returns the immutable process version context.
     *
     * @return process version, or {@code null}
     */
    public String getVersion() {
        return version;
    }

    /**
     * Returns the published Alias context.
     *
     * @return alias, or {@code null}
     */
    public String getAlias() {
        return alias;
    }

    /**
     * Returns the direct call site whose target lacked an exact Version or could not be found.
     *
     * @return call node identifier in the submitted source, or {@code null} when unavailable
     */
    public String getCallSiteId() {
        return callSiteId;
    }

    /**
     * Returns the exact child Version missing from the caller's namespace.
     *
     * @return missing dependency, or {@code null} when no exact target was identified
     */
    public ProcessRef.Version getDependency() {
        return dependencyCode == null ? null : ProcessRef.version(namespace, dependencyCode, dependencyVersion);
    }

    /**
     * Returns non-null process context fields for structured logging. The values are not redacted.
     * Source-derived call details are available separately through the diagnostic accessors.
     *
     * @return immutable insertion-ordered field map containing {@code errorCode} and {@code commitOutcome}
     */
    public Map<String, String> toLogFields() {
        Map<String, String> fields = new LinkedHashMap<>(8);
        fields.put("errorCode", String.valueOf(errorCode));
        fields.put("commitOutcome", commitOutcome.name());
        if (namespace != null) {
            fields.put("namespace", namespace);
        }
        if (code != null) {
            fields.put("code", code);
        }
        if (version != null) {
            fields.put("version", version);
        }
        if (alias != null) {
            fields.put("alias", alias);
        }
        return Collections.unmodifiableMap(fields);
    }

    /**
     * Mutable construction helper for one {@link DeploymentException} with fixed structured fields.
     *
     * <p>A builder is not thread-safe and should be discarded after {@link #build()}.
     */
    public static final class Builder {
        private final DeploymentErrorCode errorCode;
        private final String message;
        private final Throwable cause;
        private String namespace;
        private String code;
        private String version;
        private String alias;

        private Builder(DeploymentErrorCode errorCode, String message, Throwable cause) {
            this.errorCode = Objects.requireNonNull(errorCode, "errorCode");
            this.message = message;
            this.cause = cause;
        }

        /**
         * Sets the process namespace context.
         *
         * @param namespace process namespace, or {@code null}
         * @return this builder
         */
        public Builder namespace(String namespace) {
            this.namespace = namespace;
            return this;
        }

        /**
         * Sets the process code context.
         *
         * @param code process code, or {@code null}
         * @return this builder
         */
        public Builder code(String code) {
            this.code = code;
            return this;
        }

        /**
         * Sets the immutable process version context.
         *
         * @param version process version, or {@code null}
         * @return this builder
         */
        public Builder version(String version) {
            this.version = version;
            return this;
        }

        /**
         * Sets the published Alias context.
         *
         * @param alias published Alias, or {@code null}
         * @return this builder
         */
        public Builder alias(String alias) {
            this.alias = alias;
            return this;
        }

        /**
         * Constructs a new exception with the configured structured fields.
         *
         * @return deployment exception with the configured context fields
         */
        public DeploymentException build() {
            return new DeploymentException(errorCode, message, cause, namespace, code, version, alias);
        }
    }
}
