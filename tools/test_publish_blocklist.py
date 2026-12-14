import hashlib
import unittest

from publish_blocklist import validate_artifact


class PublishBlocklistTests(unittest.TestCase):
    def _valid(self, data):
        digest = hashlib.sha256(data).hexdigest()
        return {
            "schemaVersion": 1,
            "sha256": digest,
            "sizeBytes": len(data),
            "ruleCount": 1,
            "filePath": f"blocklist/versions/{digest}.txt",
        }

    def test_accepts_manifest_for_exact_payload(self):
        payload = b"example.com\n"
        self.assertEqual(validate_artifact(payload, self._valid(payload)), hashlib.sha256(payload).hexdigest())

    def test_rejects_hash_mismatch(self):
        with self.assertRaisesRegex(ValueError, "SHA-256"):
            validate_artifact(b"example.net\n", self._valid(b"example.com\n"))

    def test_rejects_path_traversal_or_unexpected_object_path(self):
        payload = b"example.com\n"
        manifest = self._valid(payload)
        manifest["filePath"] = "../../private.txt"
        with self.assertRaisesRegex(ValueError, "filePath"):
            validate_artifact(payload, manifest)

    def test_rejects_size_mismatch(self):
        payload = b"example.com\n"
        manifest = self._valid(payload)
        manifest["sizeBytes"] += 1
        with self.assertRaisesRegex(ValueError, "size"):
            validate_artifact(payload, manifest)

    def test_rejects_rule_count_mismatch_and_public_suffix(self):
        payload = b"example.com\n"
        manifest = self._valid(payload)
        manifest["ruleCount"] = 2
        with self.assertRaisesRegex(ValueError, "rules"):
            validate_artifact(payload, manifest)

        unsafe_payload = b"co.uk\n"
        unsafe_manifest = self._valid(unsafe_payload)
        with self.assertRaisesRegex(ValueError, "invalid hosts"):
            validate_artifact(unsafe_payload, unsafe_manifest)


if __name__ == "__main__":
    unittest.main()
