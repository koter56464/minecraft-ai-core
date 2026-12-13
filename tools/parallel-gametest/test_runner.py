import tempfile
import unittest
from pathlib import Path
from unittest.mock import Mock
import subprocess

from run_parallel import parse_worker_log, select_tests, stop_worker


class RunnerTest(unittest.TestCase):
    def test_exact_completion(self):
        with tempfile.TemporaryDirectory() as tmp:
            log = Path(tmp) / "client.log"
            a = "MCAICORE_TEST START a.Test\nMCAICORE_TEST DONE a.Test\n"
            b = a.replace("a.Test", "b.Test")
            for body in ("", a, a + b.splitlines()[0], b + a, a + b + b, a + a,
                         a + b + "java.lang.AssertionError: broken"):
                log.write_text(body)
                self.assertFalse(parse_worker_log(log, ["a.Test", "b.Test"])["verified"])
            log.write_text("java.lang.RuntimeException: Realms\n" + a + b)
            self.assertTrue(parse_worker_log(log, ["a.Test", "b.Test"])["verified"])

    def test_kill_is_reaped(self):
        proc = Mock()
        proc.poll.return_value = None
        proc.wait.side_effect = [subprocess.TimeoutExpired("java", 5), 1]
        stop_worker(proc)
        proc.kill.assert_called_once()
        self.assertEqual(proc.wait.call_count, 2)

    def test_unsafe_shards_rejected(self):
        for other in ("a.Test", "a.PaperRangeGameTest", "a.BackgroundSprintProbe"):
            with self.assertRaises(ValueError):
                select_tests(["a.Test", other], [], None, None, None, None)
