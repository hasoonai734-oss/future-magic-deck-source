"""droiddeck-root (Test 22: Python original and Rust port) against a fake launcher root service."""
import array
import json
import os
import signal
import socket
import struct
import subprocess
import threading
import time
import unittest

import fmd_impl

COMMAND = fmd_impl.command("droiddeck-root")


class FakeService:
    def __init__(self, script):
        self.name = "fmd-test-root-%d-%d" % (os.getpid(), time.monotonic_ns())
        self.server = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        self.server.bind("\0" + self.name)
        self.server.listen(1)
        self.script = script
        self.request = None
        self.fds = []
        self.frames = []
        self.thread = threading.Thread(target=self.serve, daemon=True)
        self.thread.start()

    def serve(self):
        conn, _ = self.server.accept()
        with conn:
            fds = array.array("i")
            data, anc, _, _ = conn.recvmsg(5, socket.CMSG_SPACE(3 * fds.itemsize))
            for level, kind, payload in anc:
                if level == socket.SOL_SOCKET and kind == socket.SCM_RIGHTS:
                    fds.frombytes(payload[: len(payload) - (len(payload) % fds.itemsize)])
            self.fds = list(fds)
            size = struct.unpack(">i", data[1:5])[0]
            body = b""
            while len(body) < size:
                body += conn.recv(size - len(body))
            self.request = json.loads(body)
            self.script(self, conn)
        for fd in self.fds:
            os.close(fd)

    def read_frame(self, conn):
        head = conn.recv(5)
        if len(head) < 5:
            return None
        n = struct.unpack(">i", head[1:])[0]
        payload = conn.recv(n) if n else b""
        self.frames.append((head[:1].decode(), payload.decode()))
        return self.frames[-1]

    def close(self):
        self.server.close()


def send(conn, kind, payload):
    conn.sendall(kind + struct.pack(">i", len(payload)) + payload)


class RootClient(unittest.TestCase):
    def run_client(self, service, *args, **env):
        environment = dict(os.environ, DROIDDECK_ROOT_SOCKET=service.name if service else "fmd-test-nobody-%d" % os.getpid(),
                           LD_PRELOAD="", PROOT_TMP_DIR="/x", PROOT_FASTPATH="1", KEEP_ME="é", **env)
        return subprocess.run(COMMAND + list(args), env=environment, capture_output=True, text=True, timeout=20,
                              cwd="/")

    def test_usage(self):
        for args in ([], ["-h"], ["--help"]):
            result = self.run_client(None, *args)
            self.assertEqual((result.returncode, result.stderr), (2, "usage: droiddeck-root [--check] command [arg ...]\n"))

    def test_unreachable_service(self):
        result = self.run_client(None, "true")
        self.assertEqual(result.returncode, 126)
        self.assertEqual(result.stderr, "droiddeck-root: Future Magic Deck's root service is not reachable: "
                                        "[Errno 111] Connection refused\n")

    def test_check_only_connects(self):
        service = FakeService(lambda s, conn: None)
        self.addCleanup(service.close)
        self.assertEqual(self.run_client(service, "--check").returncode, 0)

    def test_request_messages_and_status(self):
        def script(s, conn):
            send(conn, b"E", "warn ü".encode())
            send(conn, b"Q", b"ignored")
            send(conn, b"X", b" 7 ")
        service = FakeService(script)
        self.addCleanup(service.close)
        result = self.run_client(service, "/usr/bin/id", "-u", "a b")
        service.thread.join(5)
        self.assertEqual(result.returncode, 7)
        self.assertEqual(result.stderr, "droiddeck-root: warn ü\n")
        self.assertEqual(service.request["argv"], ["/usr/bin/id", "-u", "a b"])
        self.assertEqual(service.request["cwd"], "/")
        env = service.request["env"]
        self.assertEqual(env["KEEP_ME"], "é")
        for gone in ("LD_PRELOAD", "PROOT_TMP_DIR", "PROOT_FASTPATH", "DROIDDECK_ROOT_SOCKET"):
            self.assertNotIn(gone, env)
        self.assertEqual(len(service.fds), 3)

    def test_empty_status_and_eof(self):
        for frames, status in (([b"X", b""], 1), ([], 1), ([b"X", b"-1"], 255), ([b"X", b"1_0"], 10)):
            def script(s, conn, frames=frames):
                if frames:
                    send(conn, frames[0], frames[1])
            service = FakeService(script)
            self.addCleanup(service.close)
            with self.subTest(frames=frames):
                self.assertEqual(self.run_client(service, "x").returncode, status)

    def test_bad_status_is_an_error(self):
        service = FakeService(lambda s, conn: send(conn, b"X", b"nope"))
        self.addCleanup(service.close)
        result = self.run_client(service, "x")
        self.assertEqual(result.returncode, 1)
        self.assertTrue(result.stderr.strip().endswith("ValueError: invalid literal for int() with base 10: 'nope'"), result.stderr)

    def test_signals_are_forwarded(self):
        ready = threading.Event()

        def script(s, conn):
            ready.set()
            first = s.read_frame(conn)
            second = s.read_frame(conn)
            send(conn, b"X", b"0")
        service = FakeService(script)
        self.addCleanup(service.close)
        environment = dict(os.environ, DROIDDECK_ROOT_SOCKET=service.name)
        proc = subprocess.Popen(COMMAND + ["sleep", "100"], env=environment, stderr=subprocess.PIPE, text=True)
        self.assertTrue(ready.wait(10))
        time.sleep(0.3)
        proc.send_signal(signal.SIGTERM)
        time.sleep(0.3)
        proc.send_signal(signal.SIGUSR1)
        proc.send_signal(signal.SIGTSTP)  # ignored
        self.assertEqual(proc.wait(10), 0)
        proc.stderr.close()
        service.thread.join(5)
        self.assertEqual(service.frames, [("S", str(int(signal.SIGTERM))), ("S", str(int(signal.SIGUSR1)))])


if __name__ == "__main__":
    unittest.main()
