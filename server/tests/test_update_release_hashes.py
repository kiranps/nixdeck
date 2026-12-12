"""Exercise release automation using temporary Git repositories and a local remote."""

import base64
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


MAKEFILE = Path(__file__).resolve().parents[1] / "Makefile"
TAG = "v1.2.3"
DIGESTS = {"x86_64": "a" * 64, "aarch64": "b" * 64}
EXPECTED = "{ lib }:\n{\n  # Hashes for release " + TAG + ".\n" + "".join(
    f'  "{arch}-linux" = "sha256-{base64.b64encode(bytes.fromhex(digest)).decode()}";\n'
    for arch, digest in DIGESTS.items()
) + "}\n"


class UpdateReleaseHashesTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="nixdeck-release-test-")
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.repo = self.root / "repo"
        self.remote = self.root / "remote.git"
        self.bin = self.root / "bin"
        self.bin.mkdir()
        self.env = os.environ.copy()
        # Keep tests independent of the developer's identity, signing, and hooks.
        for key in list(self.env):
            if key.startswith("GIT_"):
                del self.env[key]
        self.env.update(
            GIT_CONFIG_GLOBAL=os.devnull,
            GIT_CONFIG_NOSYSTEM="1",
            GIT_TERMINAL_PROMPT="0",
            PATH=f"{self.bin}{os.pathsep}{self.env['PATH']}",
        )
        self.script("curl", """#!/bin/sh
case "$*" in
  *x86_64*) arch=x86_64 ;;
  *aarch64*) arch=aarch64 ;;
  *) exit 2 ;;
esac
if [ "${FAIL_DOWNLOAD:-}" = "$arch" ]; then exit 22; fi
if [ "${INVALID_CHECKSUM:-}" = "$arch" ]; then echo invalid; exit 0; fi
case "$arch" in
  x86_64) printf '%s  archive.tar.gz\\n' '""" + DIGESTS["x86_64"] + """' ;;
  aarch64) printf '%s  archive.tar.gz\\n' '""" + DIGESTS["aarch64"] + """' ;;
esac
""")
        self.script("nix", """#!/bin/sh
test "$1 $2 $3 $4 $5 $6" = 'hash convert --hash-algo sha256 --to sri' || exit 2
case "$7" in
""" + "".join(
            f"  {digest}) echo 'sha256-{base64.b64encode(bytes.fromhex(digest)).decode()}' ;;\n"
            for digest in DIGESTS.values()
        ) + "  *) exit 2 ;;\nesac\n")

    def script(self, name, content):
        path = self.bin / name
        path.write_text(content)
        path.chmod(0o755)

    def command(self, *args, cwd=None, check=True):
        return subprocess.run(
            args, cwd=cwd or self.repo, env=self.env,
            text=True, capture_output=True, check=check,
        )

    def git(self, *args):
        return self.command("git", *args).stdout.strip()

    def initialize(self, hashes="original hashes\n"):
        self.repo.mkdir()
        self.command("git", "init", "--bare", str(self.remote), cwd=self.root)
        self.command("git", "init", "-b", "main", str(self.repo), cwd=self.root)
        self.git("config", "user.name", "Release Test")
        self.git("config", "user.email", "release-test@example.invalid")
        server = self.repo / "server"
        (server / "nix").mkdir(parents=True)
        shutil.copyfile(MAKEFILE, server / "Makefile")
        (server / "Cargo.toml").write_text('[package]\nversion = "1.2.3"\n')
        self.hashes = server / "nix/release-hashes.nix"
        self.hashes.write_text(hashes)
        (self.repo / "unrelated.txt").write_text("original\n")
        self.git("add", ".")
        self.git("commit", "-m", "test fixture")
        self.git("tag", TAG)
        self.git("remote", "add", "origin", str(self.remote))
        self.git("push", "-u", "origin", "main")
        self.original_head = self.git("rev-parse", "HEAD")

    def run_target(self, success=True):
        result = self.command("make", "update-release-hashes", cwd=self.repo / "server", check=False)
        output = result.stdout + result.stderr
        if success:
            self.assertEqual(result.returncode, 0, output)
        else:
            self.assertNotEqual(result.returncode, 0, output)
        return output

    def remote_head(self):
        return self.git("--git-dir", str(self.remote), "rev-parse", "refs/heads/main")

    def test_commits_and_pushes_only_hashes_preserving_other_staged_changes(self):
        self.initialize()
        (self.repo / "unrelated.txt").write_text("staged change\n")
        self.git("add", "unrelated.txt")
        self.run_target()
        self.assertEqual(self.hashes.read_text(), EXPECTED)
        self.assertEqual(self.git("show", "--pretty=", "--name-only", "HEAD"), "server/nix/release-hashes.nix")
        self.assertEqual(self.git("log", "-1", "--format=%s"), f"build(nix): update release hashes for {TAG}")
        self.assertEqual(self.git("diff", "--cached", "--name-only"), "unrelated.txt")
        self.assertEqual(self.git("show", "HEAD:unrelated.txt"), "original")
        self.assertEqual(self.remote_head(), self.git("rev-parse", "HEAD"))
        self.assertEqual(self.git("--git-dir", str(self.remote), "tag", "--list"), "")

    def test_unchanged_hashes_skip_commit_and_push(self):
        self.initialize(hashes=EXPECTED)
        # Retain the local upstream ref, but make any attempted push fail.
        self.git("remote", "set-url", "origin", str(self.root / "missing-remote.git"))
        self.assertIn("already current", self.run_target())
        self.assertEqual(self.git("rev-parse", "HEAD"), self.original_head)
        self.assertEqual(self.remote_head(), self.original_head)

    def test_pushes_to_configured_upstream_even_when_its_branch_name_differs(self):
        self.initialize()
        self.git("push", "-u", "origin", "HEAD:refs/heads/releases")
        self.run_target()
        self.assertEqual(
            self.git("--git-dir", str(self.remote), "rev-parse", "refs/heads/releases"),
            self.git("rev-parse", "HEAD"),
        )
        self.assertEqual(self.remote_head(), self.original_head)

    def test_detached_head_rejected_before_updating(self):
        self.initialize()
        self.git("checkout", "--detach", TAG)
        self.assertIn("switch to a branch", self.run_target(success=False))
        self.assertEqual(self.hashes.read_text(), "original hashes\n")

    def test_missing_upstream_rejected_before_updating(self):
        self.initialize()
        self.git("branch", "--unset-upstream")
        self.assertIn("configured upstream", self.run_target(success=False))
        self.assertEqual(self.hashes.read_text(), "original hashes\n")

    def test_download_failure_preserves_hashes_and_does_not_commit(self):
        self.initialize()
        self.env["FAIL_DOWNLOAD"] = "aarch64"
        self.run_target(success=False)
        self.assertEqual(self.hashes.read_text(), "original hashes\n")
        self.assertEqual(self.git("rev-parse", "HEAD"), self.original_head)
        self.assertEqual(self.remote_head(), self.original_head)

    def test_invalid_checksum_preserves_hashes_and_does_not_commit(self):
        self.initialize()
        self.env["INVALID_CHECKSUM"] = "aarch64"
        self.assertIn("invalid SHA-256", self.run_target(success=False))
        self.assertEqual(self.hashes.read_text(), "original hashes\n")
        self.assertEqual(self.git("rev-parse", "HEAD"), self.original_head)

    def test_commit_failure_does_not_push(self):
        self.initialize()
        hook = self.repo / ".git/hooks/pre-commit"
        hook.write_text("#!/bin/sh\nexit 1\n")
        hook.chmod(0o755)
        self.run_target(success=False)
        self.assertEqual(self.git("rev-parse", "HEAD"), self.original_head)
        self.assertEqual(self.remote_head(), self.original_head)

    def test_push_failure_keeps_local_commit_and_prints_retry(self):
        self.initialize()
        hook = self.remote / "hooks/pre-receive"
        hook.write_text("#!/bin/sh\nexit 1\n")
        hook.chmod(0o755)
        self.assertIn("hashes committed locally but push failed; retry:", self.run_target(success=False))
        self.assertNotEqual(self.git("rev-parse", "HEAD"), self.original_head)
        self.assertEqual(self.hashes.read_text(), EXPECTED)
        self.assertEqual(self.remote_head(), self.original_head)


if __name__ == "__main__":
    unittest.main()
