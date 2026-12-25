"""Verify preview-only image selection and retention across repeated releases."""

from contextlib import redirect_stdout
from io import StringIO
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch


ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "server/backend"))
import release_storage as storage
import rollout_backend as rollout


def release(digit):
    return storage.Release(digit * 40, "sha256:" + digit * 64)


A, B, C, STOPPED, SHARED, UNKNOWN, ALIASED = map(release, "1234567")
REBUILT_C = storage.Release(C.revision, release("8").image)


class VerifiedReleaseTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.path = Path(temporary.name) / "releases.json"

    def test_successive_releases_and_rebuilt_retry_preserve_last_distinct_rollback(self):
        storage.record_verified(self.path, A, B)
        before = storage.record_verified(self.path, B, C)
        self.assertEqual(before, storage.read_verified(self.path))
        original = self.path.stat().st_ino
        self.assertEqual(before, storage.record_verified(self.path, C, C))
        self.assertEqual(original, self.path.stat().st_ino)
        storage.record_verified(self.path, C, REBUILT_C)
        self.assertEqual(storage.VerifiedReleases(REBUILT_C, B), storage.read_verified(self.path))
        self.assertEqual(0o600, self.path.stat().st_mode & 0o777)

    def test_retry_requires_the_previously_verified_active_image(self):
        storage.record_verified(self.path, B, C)
        before = self.path.read_bytes()
        with self.assertRaisesRegex(storage.StorageError, "disagrees"):
            storage.record_verified(self.path, REBUILT_C, C)
        self.assertEqual(before, self.path.read_bytes())

    def test_first_same_release_retry_cannot_invent_a_rollback_target(self):
        with self.assertRaisesRegex(storage.StorageError, "missing or invalid"):
            storage.record_verified(self.path, C, C)
        self.assertFalse(self.path.exists())

    def test_failed_publication_leaves_the_last_verified_record(self):
        verified = storage.record_verified(self.path, A, B)
        with patch.object(Path, "replace", side_effect=OSError("private path")):
            with self.assertRaises(OSError):
                storage.record_verified(self.path, B, C)
        self.assertEqual(verified, storage.read_verified(self.path))
        self.assertEqual([self.path], list(self.path.parent.iterdir()))


class StoragePreviewTest(unittest.TestCase):
    def setUp(self):
        self.verified = storage.VerifiedReleases(C, B)
        self.images = {
            item.image: [item.image, [item.tag], [f"quizmaker-backend@{item.image}"], item.revision]
            for item in (A, B, C, STOPPED, SHARED, UNKNOWN, ALIASED)
        }
        self.images[A.image][2].append(f"docker.io/library/quizmaker-backend@{A.image}")
        self.images[A.image][1].append(B.rollback_tag)
        self.images[B.image][1].append(C.rollback_tag)
        self.images[SHARED.image][1].append("private-project:shared-tag")
        self.images[UNKNOWN.image][1].append("quizmaker-backend:local-unrecognized")
        self.images[ALIASED.image][1].append(release("9").tag)
        self.containers = {"a" * 64: C.image, "b" * 64: STOPPED.image}

    def docker(self, args, reason):
        if args == ["docker", "image", "ls", "--quiet", "--no-trunc", "quizmaker-backend"]:
            return "\n".join(self.images)
        if args == ["docker", "container", "ls", "--all", "--quiet", "--no-trunc"]:
            return "\n".join(self.containers)
        if args[:5] == ["docker", "image", "inspect", "--format", storage.IMAGE_FIELDS]:
            return "\n".join(json.dumps(self.images[image]) for image in args[5:])
        if args[:5] == ["docker", "container", "inspect", "--format", storage.CONTAINER_FIELDS]:
            return "\n".join(json.dumps([container, self.containers[container]]) for container in args[5:])
        self.fail("Preview attempted an unexpected Docker operation")

    def test_lists_each_image_once_and_protects_every_ambiguous_or_live_reference(self):
        report = storage.preview(self.verified, C.tag, self.docker)
        self.assertEqual([{"image": A.image, "release_tags": sorted([A.tag, B.rollback_tag])}],
                         report["eligible"])
        protected = {item["image"]: item["reasons"] for item in report["protected"]}
        self.assertEqual(["verified-rollback"], protected[B.image])
        self.assertEqual(["active", "container-reference"], protected[C.image])
        self.assertEqual(["container-reference"], protected[STOPPED.image])
        self.assertEqual(["additional-reference"], protected[SHARED.image])
        self.assertEqual(["additional-reference"], protected[UNKNOWN.image])
        self.assertEqual(["ambiguous-release"], protected[ALIASED.image])
        self.assertEqual(6, report["protected_count"])
        self.assertEqual(1, report["eligible_count"])
        self.assertEqual(report, storage.preview(self.verified, C.tag, self.docker))
        self.assertNotIn("private-project", json.dumps(report))
        self.assertNotIn("local-unrecognized", json.dumps(report))

    def test_digest_reference_protects_an_image_even_without_an_extra_tag(self):
        self.images[A.image][2].append("private-project@sha256:" + "1" * 64)
        report = storage.preview(self.verified, C.tag, self.docker)
        self.assertEqual([], report["eligible"])
        self.assertNotIn("private-project", json.dumps(report))

    def test_repointed_rollback_tag_cannot_produce_candidates(self):
        self.images[B.image][1].remove(C.rollback_tag)
        self.images[C.image][1].append(C.rollback_tag)
        with self.assertRaisesRegex(storage.StorageError, "disagree"):
            storage.preview(self.verified, C.tag, self.docker)

    def test_drift_during_inventory_cannot_produce_candidates(self):
        before = storage.snapshot(self.docker)
        self.containers["c" * 64] = A.image
        after = storage.snapshot(self.docker)
        with patch.object(storage, "snapshot", side_effect=[before, after]):
            with self.assertRaisesRegex(storage.StorageError, "changed during preview"):
                storage.preview(self.verified, C.tag, self.docker)

    def test_rebuilt_revision_remains_visible_by_image_id_without_its_release_alias(self):
        retired_build = storage.Release(C.revision, release("9").image)
        retired_tag = storage.build_tag(C.revision, "12-1")
        live_tag = storage.build_tag(C.revision, "12-2")
        retained = storage.retained_tag(C.revision, C.image)
        self.images[C.image][1].append(retained)
        self.images[retired_build.image] = [retired_build.image, [retired_tag], [], C.revision]
        self.images[REBUILT_C.image] = [REBUILT_C.image, [live_tag], [], C.revision]
        self.containers["a" * 64] = REBUILT_C.image

        verified = storage.VerifiedReleases(REBUILT_C, B)
        # Preview still works if publishing the optional release alias failed.
        first = storage.preview(verified, live_tag, self.docker)
        self.assertIn({"image": C.image, "release_tags": sorted([C.tag, retained])}, first["eligible"])
        self.images[C.image][1].remove(C.tag)
        self.images[REBUILT_C.image][1].append(C.tag)
        report = storage.preview(verified, live_tag, self.docker)
        eligible = {item["image"]: item["release_tags"] for item in report["eligible"]}
        self.assertEqual([retained], eligible[C.image])
        self.assertEqual([retired_tag], eligible[retired_build.image])
        self.assertNotIn(REBUILT_C.image, eligible)

    def test_managed_build_tags_without_a_matching_label_are_protected(self):
        self.images[A.image] = [A.image, [storage.build_tag(A.revision, "12-1")], [], None]
        report = storage.preview(self.verified, C.tag, self.docker)
        protected = {item["image"]: item["reasons"] for item in report["protected"]}
        self.assertEqual(["ambiguous-release"], protected[A.image])

    def test_failed_inventory_does_not_change_verified_rollout_result(self):
        output = StringIO()
        with (patch.object(storage, "record_verified", return_value=self.verified),
              patch.object(rollout, "container_state", return_value=[C.image, C.tag, "true", "healthy"]),
              patch.object(storage, "preview", side_effect=rollout.RolloutError("Docker inventory unavailable")),
              redirect_stdout(output)):
            rollout.record_storage(B, C, 18080, "a" * 64, True)
        self.assertIn("preview skipped: Docker inventory unavailable", output.getvalue())
        self.assertNotIn("eligible", output.getvalue())

    def test_unconfirmed_retirement_skips_inventory(self):
        with (patch.object(storage, "record_verified", return_value=self.verified) as record,
              patch.object(storage, "preview") as preview, redirect_stdout(StringIO())):
            rollout.record_storage(B, C, 18080, "a" * 64, False)
        record.assert_called_once_with(storage.STATE_FILE, B, C)
        preview.assert_not_called()
