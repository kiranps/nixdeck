"""HTTP regression checks; run after `cargo build --locked` from server/."""
import http.client
import json
import os
from pathlib import Path
import socket
import subprocess
import tempfile
import time
import unittest


class ServiceTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.root = Path(self.directory.name)
        self.addCleanup(self.directory.cleanup)
        for port in range(8000, 9001):
            with socket.socket() as probe:
                try:
                    probe.bind(("127.0.0.1", port))
                except OSError:
                    continue
                self.port = port
                break
        else:
            self.fail("No available service port")
        environment = dict(os.environ, NIXDECK_PORT=str(self.port),
                           NIXDECK_PAIR_NOTIFY_COMMAND="touch notified")
        binary = Path(__file__).resolve().parents[1] / "target/debug/nixdeck"
        self.process = subprocess.Popen([str(binary), "run"], cwd=self.root,
                                        env=environment, stdout=subprocess.DEVNULL,
                                        stderr=subprocess.DEVNULL)
        self.addCleanup(self.stop_service)
        for _ in range(100):
            try:
                if self.request("GET", "/status")[0] == 200:
                    break
            except OSError:
                time.sleep(0.05)
        else:
            self.fail("Service did not start")

    def stop_service(self):
        self.process.terminate()
        self.process.wait(timeout=5)

    def request(self, method, path, body=None, token=None):
        connection = http.client.HTTPConnection("127.0.0.1", self.port, timeout=5)
        headers = {"Content-Type": "application/json"}
        if token:
            headers["Authorization"] = f"Bearer {token}"
        try:
            connection.request(method, path, json.dumps(body) if body is not None else None, headers)
            response = connection.getresponse()
            return response.status, response.read().decode()
        finally:
            connection.close()

    def test_notification_and_authenticated_default_actions(self):
        status, response = self.request("POST", "/pairing-request", {})
        self.assertEqual(204, status)
        self.assertEqual("", response)
        self.assertTrue((self.root / "notified").exists())
        self.assertEqual(429, self.request("POST", "/pairing-request", {})[0])
        self.assertEqual(401, self.request("GET", "/commands")[0])
        self.assertEqual(401, self.request("POST", "/run", {"name": "sleep"})[0])
        code = json.loads(self.request("GET", "/pairing-code")[1])["token"]
        status, response = self.request("POST", "/pair", {"code": code})
        self.assertEqual(200, status)
        token = json.loads(response)["token"]
        status, response = self.request("GET", "/commands", token=token)
        self.assertEqual(200, status)
        self.assertEqual(["shutdown", "sleep"], json.loads(response)["commands"])
        # Override sleep with a harmless command before exercising /run.
        scripts = {
            "sleep": "touch slept",
            "write_report": (
                "set -e\n"
                "report=report.txt\n"
                "cat > \"$report\" <<'EOF'\n"
                "first line\n"
                "second line\n"
                "EOF\n"
            ),
        }
        (self.root / "commands.json").write_text(json.dumps(scripts))
        status, response = self.request("GET", "/commands", token=token)
        self.assertEqual(200, status)
        self.assertEqual(["shutdown", "sleep", "write_report"], json.loads(response)["commands"])
        self.assertEqual(204, self.request("POST", "/run", {"name": "sleep"}, token)[0])
        self.assertTrue((self.root / "slept").exists())
        self.assertEqual(204, self.request("POST", "/run", {"name": "write_report"}, token)[0])
        self.assertEqual("first line\nsecond line\n", (self.root / "report.txt").read_text())
        self.assertEqual(404, self.request("POST", "/run", {"name": "unknown"}, token)[0])
        (self.root / "commands.json").write_text("invalid")
        self.assertEqual(500, self.request("GET", "/commands", token=token)[0])


if __name__ == "__main__":
    unittest.main()
