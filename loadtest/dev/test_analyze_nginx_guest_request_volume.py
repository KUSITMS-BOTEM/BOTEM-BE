import contextlib
import datetime
import io
import json
from pathlib import Path
import runpy
import tempfile
import unittest
from unittest.mock import patch


class GuestRequestVolumeTest(unittest.TestCase):
    def test_malformed_target_does_not_prevent_valid_request_from_being_counted(self):
        timestamp = (datetime.datetime.now(datetime.timezone.utc) - datetime.timedelta(minutes=2)).strftime(
            "%d/%b/%Y:%H:%M:%S %z"
        )
        with tempfile.TemporaryDirectory() as directory:
            log = Path(directory) / "access.log"
            log.write_text(
                f'127.0.0.1 - - [{timestamp}] "GET //[ HTTP/1.1" 400 0\n'
                f'127.0.0.1 - - [{timestamp}] "POST /api/fundings/share/test/contributions/guest/access HTTP/1.1" 200 0\n'
            )
            output = io.StringIO()
            with patch("glob.glob", return_value=[str(log)]), contextlib.redirect_stdout(output):
                runpy.run_path(str(Path(__file__).with_name("analyze-nginx-guest-request-volume.py")))

        result = json.loads(output.getvalue())
        self.assertEqual(2, result["recent_requests_all_paths"])
        self.assertEqual(1, result["categories"]["guest_auth"]["total_requests"])
        self.assertEqual({"200": 1}, result["categories"]["guest_auth"]["statuses"])


if __name__ == "__main__":
    unittest.main()
