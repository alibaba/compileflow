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
package com.alibaba.compileflow.workbench.server.deployment;

import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.api.rollout.ProcessRollout;
import com.alibaba.compileflow.deploy.api.rollout.RolloutPhase;
import com.alibaba.compileflow.deploy.api.rollout.RolloutStrategy;
import com.alibaba.compileflow.workbench.server.monitoring.ExecutionLogEntity;
import com.alibaba.compileflow.workbench.server.monitoring.ExecutionLogService;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import com.alibaba.compileflow.workbench.server.config.ConditionalOnWorkbenchExecution;
import com.alibaba.compileflow.workbench.server.config.WorkbenchExecutionProperties.Target;
import org.springframework.stereotype.Service;

/**
 * Evaluates canary health from persisted Workbench root-call statistics.
 *
 * <p>Only results submitted through the Workbench published-execution boundary enter these samples.
 * Internal child calls and external engine invocations do not add independent samples.
 *
 * <p>Route revisions bound the rollout samples; the lookback window uses the execution-log clock.
 *
 * @author yusu
 */
@Service
@ConditionalOnWorkbenchExecution(Target.PROCESS)
public class CanaryHealthService {
    static final String METRICS_SCOPE = "workbench_server";
    static final String METRICS_SOURCE = "execution_logs";
    static final long DEFAULT_LOOKBACK_MS = 10 * 60 * 1000L;
    static final int DEFAULT_MIN_CANARY_SAMPLES = 20;
    static final double DEFAULT_MAX_CANARY_ERROR_RATE = 0.05D;
    private final ExecutionLogService executionLogService;
    private final DeploymentService deploymentService;
    private final Clock clock;

    @Autowired
    public CanaryHealthService(ExecutionLogService executionLogService, DeploymentService deploymentService) {
        this(executionLogService, deploymentService, Clock.systemUTC());
    }

    CanaryHealthService(ExecutionLogService executionLogService, DeploymentService deploymentService, Clock clock) {
        this.executionLogService = executionLogService;
        this.deploymentService = deploymentService;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    private static String decide(VersionStats canary, CanaryHealthRequest request) {
        if (canary.samples < request.minCanarySamples()) {
            return "insufficient_data";
        }
        if (canary.errorRate() > request.maxCanaryErrorRate()) {
            return "unhealthy";
        }
        if (request.maxCanaryP95Ms() > 0 && canary.p95DurationMs() > request.maxCanaryP95Ms()) {
            return "unhealthy";
        }
        return "healthy";
    }

    private static String reason(String decision, VersionStats canary, CanaryHealthRequest request) {
        if ("insufficient_data".equals(decision)) {
            return "Canary sample count is below minCanarySamples.";
        }
        if ("healthy".equals(decision)) {
            return "Canary metrics are within configured thresholds.";
        }
        if (canary.errorRate() > request.maxCanaryErrorRate()) {
            return "Canary error rate breached maxCanaryErrorRate.";
        }
        return "Canary p95 latency breached maxCanaryP95Ms.";
    }

    private static void requireCanaryDeployment(ProcessRollout deployment) {
        if (deployment.getStrategy() != RolloutStrategy.CANARY) {
            throw DeploymentException.of(DeploymentErrorCode.ROLLOUT_CONFLICT,
                    "Canary health evaluation requires a canary deployment: " + deployment.getId());
        }
        if (deployment.getPhase() != RolloutPhase.IN_PROGRESS) {
            throw DeploymentException.of(DeploymentErrorCode.ROLLOUT_CONFLICT,
                    "Canary health evaluation requires an active canary deployment: " + deployment.getId());
        }
    }

    public Optional<CanaryHealthEvaluationResponse> evaluate(String deploymentId, CanaryHealthRequest request) {
        Optional<ProcessRollout> found = deploymentService.getDeployment(deploymentId);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        ProcessRollout deployment = found.orElseThrow();
        requireCanaryDeployment(deployment);
        CanaryHealthRequest thresholds = Objects.requireNonNull(request, "request");

        long endMs = clock.millis();
        long startMs = endMs - thresholds.lookbackMs();
        String canaryVersion = deployment.getTargetVersion().version();
        String baselineVersion = deployment.getBaselineVersion().version();
        VersionStats canary = new VersionStats(canaryVersion);
        VersionStats baseline = new VersionStats(baselineVersion);
        for (ExecutionLogEntity log :
                executionLogService.findForRouteBetween(deployment.getAlias().namespace(), deployment
                            .getAlias()
                            .code(), deployment.getAlias().alias(), startMs, endMs, deployment.getBaseAliasRevision(),
                        deployment.getAliasRevision())) {
            if (Objects.equals(log.getEffectiveVersion(), canaryVersion)) {
                canary.add(log);
            } else if (Objects.equals(log.getEffectiveVersion(), baselineVersion)) {
                baseline.add(log);
            }
        }

        String decision = decide(canary, thresholds);
        return Optional.of(
                new CanaryHealthEvaluationResponse(DeploymentResponseMapper.toResponse(deployment), METRICS_SCOPE,
                        METRICS_SOURCE, decision, reason(decision, canary, thresholds), canary.toResponse(),
                        baseline.toResponse(), thresholds.toResponse()));
    }

    /**
     * Immutable canary health evaluation thresholds.
     */
    public record CanaryHealthRequest(long lookbackMs, int minCanarySamples, double maxCanaryErrorRate,
            long maxCanaryP95Ms) {
        public CanaryHealthRequest {
            if (lookbackMs <= 0) {
                throw new IllegalArgumentException("lookbackMs must be greater than 0");
            }
            if (minCanarySamples <= 0) {
                throw new IllegalArgumentException("minCanarySamples must be greater than 0");
            }
            if (!Double.isFinite(maxCanaryErrorRate) || maxCanaryErrorRate < 0D || maxCanaryErrorRate > 1D) {
                throw new IllegalArgumentException("maxCanaryErrorRate must be between 0 and 1");
            }
            if (maxCanaryP95Ms < 0) {
                throw new IllegalArgumentException("maxCanaryP95Ms must be greater than or equal to 0");
            }
        }

        /**
         * Creates validated thresholds with defaults for absent fields.
         *
         * @param lookbackMs         optional lookback window
         * @param minCanarySamples   optional minimum sample count
         * @param maxCanaryErrorRate optional maximum error rate
         * @param maxCanaryP95Ms     optional p95 latency limit
         * @return immutable validated thresholds
         */
        public static CanaryHealthRequest of(Long lookbackMs, Integer minCanarySamples, Double maxCanaryErrorRate,
                Long maxCanaryP95Ms) {
            return new CanaryHealthRequest(lookbackMs == null ? DEFAULT_LOOKBACK_MS : lookbackMs,
                    minCanarySamples == null ? DEFAULT_MIN_CANARY_SAMPLES : minCanarySamples,
                    maxCanaryErrorRate == null ? DEFAULT_MAX_CANARY_ERROR_RATE : maxCanaryErrorRate,
                    maxCanaryP95Ms == null ? 0L : maxCanaryP95Ms);
        }

        private CanaryHealthThresholdsResponse toResponse() {
            return new CanaryHealthThresholdsResponse(lookbackMs(), minCanarySamples(), maxCanaryErrorRate(),
                    maxCanaryP95Ms());
        }
    }

    private static final class VersionStats {
        private final String version;
        private final List<Long> durations = new ArrayList<>();
        private int samples;
        private int failures;

        private VersionStats(String version) {
            this.version = version;
        }

        private void add(ExecutionLogEntity log) {
            samples++;
            durations.add(log.getDurationMs());
            if (!"success".equalsIgnoreCase(StringUtils.trimToEmpty(log.getStatus()))) {
                failures++;
            }
        }

        private double errorRate() {
            return samples == 0 ? 0D : (double) failures / samples;
        }

        private long p95DurationMs() {
            if (durations.isEmpty()) {
                return 0L;
            }
            List<Long> sorted = new ArrayList<>(durations);
            Collections.sort(sorted);
            int index = (int) Math.ceil(sorted.size() * 0.95D) - 1;
            return sorted.get(Math.max(0, Math.min(index, sorted.size() - 1)));
        }

        private CanaryVersionStatsResponse toResponse() {
            return new CanaryVersionStatsResponse(version, samples, failures, errorRate(), p95DurationMs());
        }
    }
}
