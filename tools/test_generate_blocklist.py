import hashlib
import unittest

from generate_blocklist import (
    Source,
    compile_hosts,
    make_manifest,
    render_blocklist,
)


class GenerateBlocklistTests(unittest.TestCase):
    def test_collapses_conditional_host_rules_and_sorts_deduplicated_hosts(self):
        source = Source(
            name="fixture",
            path="fixture.txt",
            sha="a" * 40,
            text=(
                "! comment\n"
                "||Ads.Example.com^\n"
                "||tracker.example.net^$third-party,script\n"
                "||ads.example.com^\n"
                "||path.example.org/banner.js\n"
                "||singlelabel^\n"
            ),
        )
        result = compile_hosts([source], "manual.example.org\n")
        self.assertEqual(
            result.hosts,
            ("ads.example.com", "manual.example.org", "tracker.example.net"),
        )
        self.assertEqual(result.stats["hostRules"], 3)
        self.assertEqual(result.stats["conditionalRulesCollapsed"], 1)
        self.assertEqual(result.stats["unsupportedRules"], 1)
        self.assertEqual(result.stats["invalidHosts"], 1)
        self.assertEqual(result.stats["manualHosts"], 1)

    def test_exception_suppresses_overlapping_block_candidates(self):
        source = Source(
            name="fixture",
            path="fixture.txt",
            sha="b" * 40,
            text=(
                "||example.com^\n"
                "||ads.example.com^\n"
                "||tracker.other.test^\n"
                "@@||sub.example.com/track.js$script\n"
            ),
        )
        result = compile_hosts([source], "")
        self.assertEqual(result.hosts, ("ads.example.com", "tracker.other.test"))
        self.assertEqual(result.stats["exceptionSuppressedCandidates"], 1)

    def test_manifest_hash_is_over_exact_published_bytes(self):
        source = Source(
            "fixture",
            "fixture.txt",
            "c" * 40,
            "||ads.example.com^\n",
            repository_commit="d" * 40,
        )
        result = compile_hosts([source], "")
        data = render_blocklist(result)
        manifest = make_manifest(data, result, [source], generated_at="2026-12-14T00:00:00Z")
        self.assertEqual(manifest["sha256"], hashlib.sha256(data).hexdigest())
        self.assertEqual(manifest["sizeBytes"], len(data))
        self.assertEqual(manifest["filePath"], f"blocklist/versions/{manifest['sha256']}.txt")
        self.assertEqual(manifest["sources"][0]["gitBlobSha"], "c" * 40)
        self.assertEqual(manifest["sourceCommit"], "d" * 40)

    def test_invalid_manual_host_fails_closed(self):
        with self.assertRaises(ValueError):
            compile_hosts([], "https://not-a-host.example/path\n")

    def test_empty_generation_is_rejected(self):
        with self.assertRaises(ValueError):
            compile_hosts([], "# only comment\n")


if __name__ == "__main__":
    unittest.main()
