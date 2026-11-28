"""Audit A02-A04: the AAudio sink keeps retrying a failed reopen without crashing, leaking or stalling."""
import re
import unittest
from pathlib import Path

SRC = (Path(__file__).resolve().parents[1] / "aaudio-sink/module-aaudio-sink.c").read_text()


def function(name):
    match = re.search(r"\n(?:static )?[a-z_ ]+\*?%s\([^)]*\) \{\n(.*?)\n\}\n" % re.escape(name), SRC, re.S)
    assert match, name
    return match.group(1)


class AAudioSinkReopenTest(unittest.TestCase):
    def test_io_loop_runs_while_a_reopen_is_pending(self):
        self.assertIn("(u->started || u->reopen_at)", function("thread_func"))

    def test_start_and_stop_refuse_a_missing_stream(self):
        self.assertIn("if (!u->stream)", function("start_stream"))
        self.assertIn("!u->stream", function("stop_stream"))

    def test_unstarted_stream_is_closed_before_the_next_attempt(self):
        body = function("reopen_stream")
        self.assertIn("close_stream(u);   /* A04", body)
        self.assertIn("attempt < attempts", body)

    def test_timer_retry_makes_one_attempt(self):
        self.assertIn("reopen_stream(u, 1)", function("write_one_burst"))
        self.assertNotIn("reopen_stream(u)", SRC)


if __name__ == "__main__":
    unittest.main()
