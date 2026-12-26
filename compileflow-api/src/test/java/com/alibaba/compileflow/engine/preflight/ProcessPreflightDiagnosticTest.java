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
package com.alibaba.compileflow.engine.preflight;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.ErrorCode;
import org.junit.jupiter.api.Test;

class ProcessPreflightDiagnosticTest {
    @Test
    void preservesBoundedLocationsAndReportSnapshot() {
        var diagnostic = new ProcessPreflightDiagnostic(ErrorCode.CF_VALIDATION_005, "sendMail", "action");
        var report = ProcessPreflightReport
            .builder()
            .code("flow")
            .addItem(ProcessPreflightReport.ItemType.RUNTIME_CHECK, ProcessPreflightReport.ItemStatus.FAIL, 1L,
                    "local compiler detail", diagnostic)
            .build();
        assertThat(report.getItems().get(0).getDiagnostic()).isEqualTo(diagnostic);
    }

    @Test
    void omitsUnboundedOrSourceLikeLocations() {
        var diagnostic = new ProcessPreflightDiagnostic(ErrorCode.CF_VALIDATION_002, "node\nSOURCE_SECRET",
                "action.\"SOURCE_SECRET\"");
        assertThat(diagnostic.nodeId()).isNull();
        assertThat(diagnostic.fieldPath()).isNull();
        assertThat(new ProcessPreflightDiagnostic(ErrorCode.CF_COMPILE_002, "x".repeat(513), "x".repeat(129)).nodeId())
            .isNull();
        var localized =
                new ProcessPreflightDiagnostic(ErrorCode.CF_COMPILE_002, "复核" + "🚚".repeat(510), "x".repeat(129));
        assertThat(localized.nodeId()).isEqualTo("复核" + "🚚".repeat(510));
        assertThat(localized.fieldPath()).isNull();
        assertThat(ProcessPreflightDiagnostic.safeNodeId("🚚".repeat(513))).isNull();
        assertThat(ProcessPreflightDiagnostic.safeNodeId("user.get()")).isNull();
        assertThat(ProcessPreflightDiagnostic.safeNodeId("$root")).isEqualTo("$root");
        assertThatThrownBy(() -> new ProcessPreflightDiagnostic(null, "node", "action"))
            .isInstanceOf(NullPointerException.class);
    }
}
