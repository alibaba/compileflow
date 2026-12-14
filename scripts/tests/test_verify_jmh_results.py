import json
import tempfile
import unittest
from pathlib import Path

from scripts.verify_jmh_results import verify_results


BENCHMARK = "com.alibaba.compileflow.benchmarks.ExampleBenchmark.execute"


def result(
    raw_data: list[list[float]],
    score_error: float | str = 0.5,
    params: dict[str, str] | None = None,
) -> dict:
    return {
        "benchmark": BENCHMARK,
        "mode": "thrpt",
        "forks": 2,
        "threads": 4,
        "measurementIterations": 3,
        "primaryMetric": {
            "score": 42.0,
            "scoreError": score_error,
            "scoreConfidence": [41.5, 42.5],
            "scoreUnit": "ops/ms",
            "rawData": raw_data,
        },
        "secondaryMetrics": {},
        "params": params or {},
    }


def sample_time_result() -> dict:
    return {
        "benchmark": BENCHMARK,
        "mode": "sample",
        "forks": 2,
        "threads": 4,
        "measurementIterations": 3,
        "primaryMetric": {
            "score": 42.0,
            "scoreError": 0.5,
            "scoreConfidence": [41.5, 42.5],
            "scoreUnit": "us/op",
            "scorePercentiles": {
                "0.0": 40.0,
                "50.0": 42.0,
                "90.0": 44.0,
                "95.0": 45.0,
                "99.0": 46.0,
                "99.9": 46.5,
                "99.99": 46.8,
                "99.999": 46.9,
                "99.9999": 46.95,
                "100.0": 47.0,
            },
            "rawDataHistogram": [
                [[[40.0, 1]], [[41.0, 1]], [[42.0, 1]]],
                [[[43.0, 1]], [[44.0, 1]], [[45.0, 1]]],
            ],
        },
        "secondaryMetrics": {
            "p0.50": {
                "score": 42.0,
                "scoreError": "NaN",
                "scoreConfidence": ["NaN", "NaN"],
                "scoreUnit": "us/op",
                "scorePercentiles": {
                    percentile: 42.0
                    for percentile in ("0.0", "50.0", "90.0", "95.0", "99.0",
                                       "99.9", "99.99", "99.999", "99.9999", "100.0")
                },
                "rawData": [[40.0, 41.0, 42.0], [43.0, 44.0, 45.0]],
            }
        },
    }


class VerifyJmhResultsTest(unittest.TestCase):

    def verify(self, payload: object, *, require_allocation: bool = False) -> list[str]:
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "results.json"
            path.write_text(json.dumps(payload), encoding="utf-8")
            return verify_results(path, {BENCHMARK}, 2, 3, 4, require_allocation=require_allocation)

    def test_required_allocation_covers_every_iteration_and_checks_units_and_score(self) -> None:
        entry = result([[40, 42, 44], [42, 42, 42]])
        self.assertTrue(self.verify([entry], require_allocation=True))
        allocation = {**entry["primaryMetric"], "scoreUnit": "B/op"}
        entry["secondaryMetrics"]["gc.alloc.rate.norm"] = allocation
        self.assertEqual([], self.verify([entry], require_allocation=True))
        for change in ({"scoreUnit": "MB/sec"}, {"score": 43},
                       {"rawData": [[40, 44], [42, 42, 42]]}, {"rawData": [[-1, 85, 42], [42, 42, 42]]}):
            with self.subTest(change=change):
                entry["secondaryMetrics"]["gc.alloc.rate.norm"] = {**allocation, **change}
                self.assertTrue(self.verify([entry], require_allocation=True))

    def test_accepts_complete_finite_results(self) -> None:
        errors = self.verify([result([[40.0, 41.0, 42.0], [43.0, 44.0, 45.0]])])

        self.assertEqual([], errors)

    def test_rejects_missing_or_unknown_measurement_mode(self) -> None:
        for value in (None, "", "all", "bogus", [], {}):
            with self.subTest(mode=value):
                payload = result([[40.0, 41.0, 42.0], [43.0, 44.0, 45.0]])
                if value is None:
                    payload.pop("mode")
                else:
                    payload["mode"] = value
                errors = self.verify([payload])
                self.assertTrue(any("mode=" in error for error in errors), errors)

    def test_requires_expected_mode_even_when_other_measurements_are_complete(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "results.json"
            payload = result([[40.0, 41.0, 42.0], [43.0, 44.0, 45.0]])
            for mode in ("thrpt", "avgt", "ss"):
                with self.subTest(mode=mode):
                    payload["mode"] = mode
                    path.write_text(json.dumps([payload]), encoding="utf-8")
                    self.assertEqual([], verify_results(path, {BENCHMARK}, 2, 3, 4, expected_mode=mode))
                    errors = verify_results(path, {BENCHMARK}, 2, 3, 4, expected_mode="sample")
                    self.assertTrue(any("mode=" in error for error in errors), errors)
            path.write_text(json.dumps([sample_time_result()]), encoding="utf-8")
            self.assertEqual([], verify_results(path, {BENCHMARK}, 2, 3, 4, expected_mode="sample"))
            self.assertTrue(verify_results(path, {BENCHMARK}, 2, 3, 4, expected_mode="thrpt"))

    def test_requires_positive_thread_count_without_explicit_expectation(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "results.json"
            payload = result([[40.0, 41.0, 42.0], [43.0, 44.0, 45.0]])
            for threads in (None, 0, -1, True, 1.0):
                with self.subTest(threads=threads):
                    payload["threads"] = threads
                    path.write_text(json.dumps([payload]), encoding="utf-8")
                    errors = verify_results(path, {BENCHMARK}, 2, 3)
                    self.assertTrue(any("threads=" in error for error in errors), errors)

    def test_rejects_non_integer_execution_counts(self) -> None:
        for field, forks, iterations, threads in (
            ("forks", 1, 3, 4),
            ("measurementIterations", 3, 1, 4),
            ("threads", 2, 3, 1),
        ):
            for value in (True, 1.0):
                with self.subTest(field=field, value=value):
                    payload = result([
                        [40.0 + index for index in range(iterations)]
                        for _ in range(forks)
                    ])
                    payload.update(forks=forks, measurementIterations=iterations, threads=threads)
                    with tempfile.TemporaryDirectory() as directory:
                        path = Path(directory) / "results.json"
                        path.write_text(json.dumps([payload]), encoding="utf-8")
                        self.assertEqual([], verify_results(
                            path, {BENCHMARK}, forks, iterations, threads
                        ))
                        payload[field] = value
                        path.write_text(json.dumps([payload]), encoding="utf-8")
                        errors = verify_results(path, {BENCHMARK}, forks, iterations, threads)
                    self.assertTrue(any(f"{field}=" in error for error in errors), errors)

    def test_requires_complete_primary_uncertainty_metrics(self) -> None:
        for sample in (False, True):
            for field, values in (
                ("scoreError", (None, True, "0.5")),
                ("scoreConfidence", (None, [], [41.5], [41.5, 42.5, 43.5],
                                     [41.5, True], ["41.5", 42.5], {})),
            ):
                for missing, value in ((True, None), *((False, item) for item in values)):
                    with self.subTest(sample=sample, field=field, missing=missing, value=value):
                        payload = sample_time_result() if sample else result(
                            [[40.0, 41.0, 42.0], [43.0, 44.0, 45.0]]
                        )
                        if missing:
                            payload["primaryMetric"].pop(field)
                        else:
                            payload["primaryMetric"][field] = value
                        errors = self.verify([payload])
                        self.assertTrue(any(f"primaryMetric.{field}" in error for error in errors), errors)

    def test_single_shot_nan_remains_outside_finite_evidence_policy(self) -> None:
        # JMH 1.37 legitimately emits NaN uncertainty for <= 2 samples.
        # This gate already requires finite primary statistics; retain that policy.
        payload = result([[42.0]], "NaN")
        payload.update(mode="ss", forks=1, measurementIterations=1)
        payload["primaryMetric"]["scoreConfidence"] = ["NaN", "NaN"]
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "results.json"
            path.write_text(json.dumps([payload]), encoding="utf-8")
            errors = verify_results(path, {BENCHMARK}, 1, 1, 4)
        self.assertTrue(any("primaryMetric.scoreError is not finite" in error for error in errors), errors)
        self.assertTrue(any("primaryMetric.scoreConfidence[0] is not finite" in error for error in errors), errors)

    def test_accepts_complete_secondary_metrics_with_sparse_iterations(self) -> None:
        # JMH omits an iteration when that secondary result is absent (for
        # example, a trial-level profiler), but retains one array per fork.
        for raw_data in (
            [[40.0, 41.0, 42.0], [43.0, 44.0, 45.0]],
            [[40.0], [43.0, 44.0]],
            [[], []],
        ):
            with self.subTest(raw_data=raw_data):
                payload = result([[40.0, 41.0, 42.0], [43.0, 44.0, 45.0]])
                metric = dict(payload["primaryMetric"], scoreUnit="B/op", rawData=raw_data)
                payload["secondaryMetrics"]["gc.alloc.rate.norm"] = metric
                self.assertEqual([], self.verify([payload]))

    def test_rejects_malformed_secondary_metric_objects(self) -> None:
        for metric in (None, True, 42.0, "corrupt", [], {}):
            with self.subTest(metric=metric):
                payload = result([[40.0, 41.0, 42.0], [43.0, 44.0, 45.0]])
                payload["secondaryMetrics"]["gc.alloc.rate.norm"] = metric
                errors = self.verify([payload])
                self.assertTrue(any("secondaryMetrics.gc.alloc.rate.norm" in error for error in errors), errors)

    def test_rejects_incomplete_or_non_numeric_secondary_metrics(self) -> None:
        for field, values in (
            ("score", (None, True, "42", [], {})),
            ("scoreError", (None, True, "0.5")),
            ("scoreConfidence", (None, [], [41.5], [41.5, 42.5, 43.5],
                                 [41.5, True], ["41.5", 42.5], {})),
            ("scoreUnit", (None, "", 42)),
        ):
            for missing, value in ((True, None), *((False, item) for item in values)):
                with self.subTest(field=field, missing=missing, value=value):
                    payload = result([[40.0, 41.0, 42.0], [43.0, 44.0, 45.0]])
                    metric = dict(payload["primaryMetric"], scoreUnit="B/op")
                    if missing:
                        metric.pop(field)
                    else:
                        metric[field] = value
                    payload["secondaryMetrics"]["gc.alloc.rate.norm"] = metric
                    errors = self.verify([payload])
                    self.assertTrue(any(
                        f"secondaryMetrics.gc.alloc.rate.norm.{field}" in error for error in errors
                    ), errors)

    def test_rejects_malformed_secondary_raw_measurements(self) -> None:
        values = (None, {}, [], [[1.0, 2.0, 3.0]], [[1.0], [2.0], [3.0]],
                  [[1.0, 2.0, 3.0, 4.0], []], [None, []],
                  [[True], []], [["42"], []], [[{}], []])
        for missing, raw_data in ((True, None), *((False, item) for item in values)):
            with self.subTest(missing=missing, raw_data=raw_data):
                payload = result([[40.0, 41.0, 42.0], [43.0, 44.0, 45.0]])
                metric = dict(payload["primaryMetric"], scoreUnit="B/op")
                if missing:
                    metric.pop("rawData")
                else:
                    metric["rawData"] = raw_data
                payload["secondaryMetrics"]["gc.alloc.rate.norm"] = metric
                errors = self.verify([payload])
                self.assertTrue(any(
                    "secondaryMetrics.gc.alloc.rate.norm.rawData" in error for error in errors
                ), errors)

    def test_accepts_jmh_gc_sum_metrics_with_undefined_errors(self) -> None:
        for name, unit in (("gc.count", "counts"), ("gc.time", "ms")):
            with self.subTest(metric=name):
                payload = result([[40.0, 41.0, 42.0], [43.0, 44.0, 45.0]])
                payload["secondaryMetrics"][name] = {
                    "score": 21.0,
                    "scoreError": "NaN",
                    "scoreConfidence": [21.0, 21.0],
                    "scoreUnit": unit,
                    "rawData": [[1.0, 2.0, 3.0], [4.0, 5.0, 6.0]],
                }
                self.assertEqual([], self.verify([payload]))

    def test_rejects_malformed_gc_sum_metrics(self) -> None:
        changes = [
            ("score", "NaN"),
            ("score", "Infinity"),
            ("score", True),
            ("scoreError", "Infinity"),
            ("scoreError", float("nan")),
            ("scoreConfidence", [20.0, 22.0]),
            ("scoreConfidence", ["NaN", "NaN"]),
            ("scoreConfidence", [True, True]),
            ("scoreUnit", "B/op"),
            ("rawData", [[1.0, 2.0, 3.0], [4.0, "NaN", 6.0]]),
            ("rawData", [[1.0, 2.0, 3.0], [4.0, float("inf"), 6.0]]),
            ("rawData", [[1.0, 2.0, 3.0], [4.0, "5", 6.0]]),
            ("rawData", [[1.0, 2.0, 3.0], [4.0, True, 6.0]]),
            ("rawData", [[1.0, 2.0, 3.0], [4.0, 5.0]]),
            ("rawData", None),
        ]
        for name, unit in (("gc.count", "counts"), ("gc.time", "ms")):
            for field, replacement in changes:
                with self.subTest(metric=name, field=field, replacement=replacement):
                    payload = result([[40.0, 41.0, 42.0], [43.0, 44.0, 45.0]])
                    metric = {
                        "score": 21.0,
                        "scoreError": "NaN",
                        "scoreConfidence": [21.0, 21.0],
                        "scoreUnit": unit,
                        "rawData": [[1.0, 2.0, 3.0], [4.0, 5.0, 6.0]],
                    }
                    metric[field] = replacement
                    payload["secondaryMetrics"][name] = metric
                    self.assertTrue(self.verify([payload]))

    def test_gc_sum_exception_does_not_apply_to_other_or_primary_metrics(self) -> None:
        for name in ("gc.alloc.rate", "gc.alloc.rate.norm", "unknown.counter"):
            with self.subTest(metric=name):
                payload = result([[40.0, 41.0, 42.0], [43.0, 44.0, 45.0]])
                payload["secondaryMetrics"][name] = {
                    "score": 21.0,
                    "scoreError": "NaN",
                    "scoreConfidence": [21.0, 21.0],
                    "scoreUnit": "counts",
                    "rawData": [[1.0, 2.0, 3.0], [4.0, 5.0, 6.0]],
                }
                self.assertTrue(self.verify([payload]))
        for error in ("NaN", "Infinity", "-Infinity"):
            with self.subTest(primary_error=error):
                payload = result([[40.0, 41.0, 42.0], [43.0, 44.0, 45.0]], error)
                payload["primaryMetric"]["scoreConfidence"] = [42.0, 42.0]
                self.assertTrue(self.verify([payload]))

    def test_rejects_non_numeric_raw_measurements(self) -> None:
        for measurement in (None, True, "42", {}, []):
            with self.subTest(measurement=measurement):
                errors = self.verify([result([[measurement, 41.0, 42.0], [43.0, 44.0, 45.0]])])
                self.assertTrue(any("finite number" in error for error in errors))

    def test_accepts_distinct_parameter_combinations_for_one_benchmark(self) -> None:
        raw_data = [[40.0, 41.0, 42.0], [43.0, 44.0, 45.0]]
        payload = [
            result(raw_data, params={"snapshotBytes": "16384"}),
            result(raw_data, params={"snapshotBytes": "65536"}),
        ]

        errors = self.verify(payload)

        self.assertEqual([], errors)

    def test_rejects_duplicate_benchmark_and_parameter_identity(self) -> None:
        raw_data = [[40.0, 41.0, 42.0], [43.0, 44.0, 45.0]]
        payload = [
            result(raw_data, params={"snapshotBytes": "16384"}),
            result(raw_data, params={"snapshotBytes": "16384"}),
        ]

        errors = self.verify(payload)

        self.assertTrue(any("duplicate benchmark result" in error for error in errors))

    def test_checks_expected_parameter_values(self) -> None:
        raw_data = [[40.0, 41.0, 42.0], [43.0, 44.0, 45.0]]
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "results.json"
            path.write_text(
                json.dumps([result(raw_data, params={"snapshotBytes": "65536"})]),
                encoding="utf-8",
            )

            errors = verify_results(
                path,
                {BENCHMARK},
                2,
                3,
                4,
                {"snapshotBytes": "16384"},
            )

        self.assertTrue(any("params['snapshotBytes']" in error for error in errors))

    def test_rejects_partial_fork_measurements(self) -> None:
        errors = self.verify([result([[40.0], [43.0, 44.0, 45.0]])])

        self.assertTrue(any("has 1 measurement(s), expected 3" in error for error in errors))

    def test_rejects_jmh_nan_tokens(self) -> None:
        errors = self.verify(
            [result([[40.0, 41.0, 42.0], [43.0, 44.0, 45.0]], "NaN")]
        )

        self.assertTrue(any("is not finite: 'NaN'" in error for error in errors))

    def test_rejects_missing_and_unexpected_benchmarks(self) -> None:
        payload = result([[40.0, 41.0, 42.0], [43.0, 44.0, 45.0]])
        payload["benchmark"] = "com.example.Unexpected.run"

        errors = self.verify([payload])

        self.assertTrue(any("missing benchmark result" in error for error in errors))
        self.assertTrue(any("unexpected benchmark result" in error for error in errors))

    def test_accepts_sample_time_histograms_and_jmh_nan_auxiliary_errors(self) -> None:
        errors = self.verify([sample_time_result()])

        self.assertEqual([], errors)

    def test_rejects_partial_sample_time_histograms(self) -> None:
        payload = sample_time_result()
        payload["primaryMetric"]["rawDataHistogram"][0] = payload["primaryMetric"][
            "rawDataHistogram"
        ][0][:1]

        errors = self.verify([payload])

        self.assertTrue(any("has 1 measurement(s), expected 3" in error for error in errors))

    def test_rejects_missing_sample_time_percentiles(self) -> None:
        payload = sample_time_result()
        del payload["primaryMetric"]["scorePercentiles"]["99.0"]

        errors = self.verify([payload])

        self.assertTrue(any("scorePercentiles is missing 99.0" in error for error in errors))

    def test_rejects_non_finite_sample_time_primary_metric(self) -> None:
        payload = sample_time_result()
        payload["primaryMetric"]["score"] = "NaN"

        errors = self.verify([payload])

        self.assertTrue(any("primaryMetric.score is not finite" in error for error in errors))


    def test_accepts_all_jmh_primary_percentile_derivatives(self) -> None:
        for name, percentile in (
            ("p0.00", "0.0"), ("p0.50", "50.0"), ("p0.90", "90.0"), ("p0.95", "95.0"),
            ("p0.99", "99.0"), ("p0.999", "99.9"), ("p0.9999", "99.99"), ("p1.00", "100.0"),
        ):
            with self.subTest(metric=name):
                payload = sample_time_result()
                metric = payload["secondaryMetrics"].pop("p0.50")
                score = payload["primaryMetric"]["scorePercentiles"][percentile]
                metric["score"] = score
                metric["scorePercentiles"] = {key: score for key in metric["scorePercentiles"]}
                payload["secondaryMetrics"][name] = metric
                self.assertEqual([], self.verify([payload]))

    def test_rejects_malformed_sample_percentile_derivatives(self) -> None:
        changes = [
            ("score", "NaN"), ("score", "+INF"), ("score", "-INF"), ("score", True),
            ("score", 42.5), ("scoreError", "+INF"), ("scoreError", float("nan")),
            ("scoreConfidence", ["NaN", 42.0]), ("scoreConfidence", ["+INF", "-INF"]),
            ("scoreUnit", "ops/ms"), ("scoreUnit", None),
            ("scorePercentiles", {}), ("scorePercentiles", {"50.0": "NaN"}),
            ("scorePercentiles", {"50.0": 43.0}),
            ("rawData", [[40.0, 41.0, 42.0], [43.0, 44.0]]),
            ("rawData", [[40.0, 41.0, 42.0], [43.0, "+INF", 45.0]]),
            ("rawData", [[40.0, 41.0, 42.0], [43.0, True, 45.0]]),
            ("rawData", None), ("extra", {"unexpected": "NaN"}),
        ]
        for field, value in changes:
            with self.subTest(field=field, value=value):
                payload = sample_time_result()
                payload["secondaryMetrics"]["p0.50"][field] = value
                self.assertTrue(self.verify([payload]))

    def test_sample_percentile_exception_does_not_apply_to_unknown_metrics(self) -> None:
        for name in ("p0.5", "custom:p0.50", "gc.alloc.rate"):
            with self.subTest(metric=name):
                payload = sample_time_result()
                payload["secondaryMetrics"][name] = payload["secondaryMetrics"].pop("p0.50")
                self.assertTrue(self.verify([payload]))

    def test_sample_mode_checks_other_secondary_metrics(self) -> None:
        for name, unit in (("gc.count", "counts"), ("gc.time", "ms")):
            with self.subTest(metric=name):
                payload = sample_time_result()
                metric = {
                    "score": 21.0, "scoreError": "NaN", "scoreConfidence": [21.0, 21.0],
                    "scoreUnit": unit, "rawData": [[1.0, 2.0, 3.0], [4.0, 5.0, 6.0]],
                }
                payload["secondaryMetrics"][name] = metric
                self.assertEqual([], self.verify([payload]))
                metric["score"] = "NaN"
                self.assertTrue(self.verify([payload]))
        payload = sample_time_result()
        payload["secondaryMetrics"]["other"] = {"score": float("inf")}
        self.assertTrue(self.verify([payload]))

    def test_rejects_actual_jmh_infinity_tokens(self) -> None:
        for sample in (False, True):
            for token in ("+INF", "-INF"):
                for primary in (False, True):
                    with self.subTest(sample=sample, token=token, primary=primary):
                        payload = sample_time_result() if sample else result(
                            [[40.0, 41.0, 42.0], [43.0, 44.0, 45.0]]
                        )
                        if primary:
                            payload["primaryMetric"]["scoreError"] = token
                        else:
                            payload["secondaryMetrics"]["counter"] = {
                                "score": 42.0, "scoreError": token,
                            }
                        self.assertTrue(any(
                            f"is not finite: {token!r}" in error for error in self.verify([payload])
                        ))


if __name__ == "__main__":
    unittest.main()
