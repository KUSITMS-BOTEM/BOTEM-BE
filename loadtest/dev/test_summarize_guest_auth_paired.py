import importlib.util
from pathlib import Path
import unittest


module_path = Path(__file__).with_name("summarize-guest-auth-paired.py")
spec = importlib.util.spec_from_file_location("guest_auth_paired", module_path)
paired = importlib.util.module_from_spec(spec)
spec.loader.exec_module(paired)


class PairedSummaryTest(unittest.TestCase):
    def measurements(self):
        rows = []
        for environment in (1, 2):
            for scenario in ("concentrated", "distributed"):
                for requests in (32, 100):
                    for pair in range(1, 7):
                        baseline_first = pair in (1, 4, 5)
                        for variant in ("baseline", "improved"):
                            rows.append({
                                "environment": environment, "scenario": scenario, "requests": requests,
                                "pair": pair, "variant": variant,
                                "order": 1 if (variant == "baseline") == baseline_first else 2,
                                "p95Ms": 100.0 if variant == "baseline" else 50.0,
                                "throughputPerSecond": 10.0, "rowLockWaits": 0,
                                "rowLockTimeMs": 0, "poolMaxPending": 0,
                            })
        return rows

    def test_reports_paired_change_and_complete_results(self):
        summaries = paired.summarize(self.measurements())
        self.assertEqual(4, len(summaries))
        for summary in summaries:
            self.assertEqual(12, len(summary["pairs"]))
            self.assertEqual(-50.0, summary["paired_change_median_percent"])
            self.assertEqual(12, summary["improved_lower_count"])

    def test_rejects_order_imbalance_in_either_environment(self):
        rows = self.measurements()
        for row in rows:
            if row["environment"] == 1 and row["scenario"] == "concentrated" and row["requests"] == 32:
                row["order"] = 1 if row["variant"] == "baseline" else 2
        with self.assertRaisesRegex(ValueError, "unbalanced ordering"):
            paired.summarize(rows)


if __name__ == "__main__":
    unittest.main()
