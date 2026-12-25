"""Record verified rollout identities and preview Docker release retention."""

from __future__ import annotations

from dataclasses import asdict, dataclass
import json
import os
from pathlib import Path
import re
import tempfile


REPOSITORY = "quizmaker-backend:"
SHA = re.compile(r"[a-f0-9]{40}")
IMAGE = re.compile(r"sha256:[a-f0-9]{64}")
CONTAINER = re.compile(r"[a-f0-9]{64}")
RELEASE_TAG = re.compile(REPOSITORY + r"([a-f0-9]{40})")
BUILD_TAG = re.compile(REPOSITORY + r"build-([a-f0-9]{40})-[0-9]+-[0-9]+")
RETAINED_TAG = re.compile(REPOSITORY + r"retained-([a-f0-9]{40})-([a-f0-9]{64})")
ROLLBACK_TAG = re.compile(REPOSITORY + r"rollback-(?:[a-f0-9]{12}|[a-f0-9]{40})")
BACKEND_DIGEST = re.compile(r"(?:docker\.io/library/)?quizmaker-backend@sha256:[a-f0-9]{64}")
STATE_FILE = Path("backend-release-storage.json")


class StorageError(Exception):
    """An inventory or release identity cannot support a retention decision."""


def build_tag(release, deployment):
    return f"{REPOSITORY}build-{release}-{deployment}"


def retained_tag(release, image):
    return f"{REPOSITORY}retained-{release}-{image.split(':', 1)[1]}"


@dataclass(frozen=True)
class Release:
    revision: str
    image: str

    @property
    def tag(self):
        return f"{REPOSITORY}{self.revision}"

    @property
    def rollback_tag(self):
        return f"{REPOSITORY}rollback-{self.revision}"


@dataclass(frozen=True)
class VerifiedReleases:
    active: Release
    rollback: Release


def read_verified(path):
    try:
        with path.open(encoding="ascii") as source:
            serialized = source.read(1025)
        if len(serialized) > 1024:
            raise ValueError
        payload = json.loads(serialized)
        verified = VerifiedReleases(Release(**payload["active"]), Release(**payload["rollback"]))
        for release in (verified.active, verified.rollback):
            if not SHA.fullmatch(release.revision) or not IMAGE.fullmatch(release.image):
                raise ValueError
        if (verified.active.revision == verified.rollback.revision
                or verified.active.image == verified.rollback.image):
            raise ValueError
        return verified
    except (KeyError, OSError, TypeError, ValueError):
        raise StorageError("Verified rollback identity is missing or invalid") from None


def record_verified(path, previous, active):
    if previous.revision == active.revision:
        saved = read_verified(path)
        if saved.active != previous or active.image == saved.rollback.image:
            raise StorageError("Repeated release disagrees with verified rollback identity")
        verified = VerifiedReleases(active, saved.rollback)
        if verified == saved:
            return saved
    else:
        if previous.image == active.image:
            raise StorageError("Different releases resolved to the same image")
        verified = VerifiedReleases(active, previous)

    # The route and this record are separate. Readers check the serving image again,
    # so a crash before the rename cannot authorize candidates for the new release.
    with tempfile.NamedTemporaryFile(mode="w", encoding="ascii", dir=path.parent,
                                     prefix=f".{path.name}.", delete=False) as target:
        temporary = Path(target.name)
        try:
            json.dump(asdict(verified), target)
            target.flush()
            os.fsync(target.fileno())
            temporary.replace(path)
        finally:
            temporary.unlink(missing_ok=True)
    return verified


@dataclass(frozen=True)
class ImageReferences:
    tags: frozenset[str]
    digests: frozenset[str]
    revision: str | None


IMAGE_FIELDS = ('[{{json .Id}},{{json .RepoTags}},{{json .RepoDigests}},'
                '{{if .Config.Labels}}{{json (index .Config.Labels "org.opencontainers.image.revision")}}'
                '{{else}}null{{end}}]')
CONTAINER_FIELDS = '[{{json .Id}},{{json .Image}}]'


def inspect_rows(run, resource, ids, fields):
    for start in range(0, len(ids), 64):
        output = run(["docker", resource, "inspect", "--format", fields, *ids[start:start + 64]],
                     "Docker storage references are unavailable")
        for line in output.splitlines():
            yield json.loads(line)


def reference_set(values):
    if values is None:
        return frozenset()
    if not isinstance(values, list) or any(not isinstance(value, str) for value in values):
        raise ValueError
    return frozenset(values)


def snapshot(run):
    try:
        image_ids = sorted(set(run(["docker", "image", "ls", "--quiet", "--no-trunc", "quizmaker-backend"],
                                   "Docker release inventory is unavailable").splitlines()))
        container_ids = sorted(set(run(["docker", "container", "ls", "--all", "--quiet", "--no-trunc"],
                                       "Docker container inventory is unavailable").splitlines()))
        if (any(not IMAGE.fullmatch(value) for value in image_ids)
                or any(not CONTAINER.fullmatch(value) for value in container_ids)):
            raise ValueError

        images = {}
        for image, tags, digests, revision in inspect_rows(run, "image", image_ids, IMAGE_FIELDS):
            if image in images or (revision is not None and not isinstance(revision, str)):
                raise ValueError
            images[image] = ImageReferences(reference_set(tags), reference_set(digests), revision)
        containers = {}
        for container, image in inspect_rows(run, "container", container_ids, CONTAINER_FIELDS):
            if container in containers or not IMAGE.fullmatch(image):
                raise ValueError
            containers[container] = image
        tags = [tag for image in images.values() for tag in image.tags]
        if (images.keys() != set(image_ids) or containers.keys() != set(container_ids)
                or len(tags) != len(set(tags))):
            raise ValueError
        return images, containers
    except (TypeError, ValueError):
        raise StorageError("Docker storage inventory is inconsistent") from None


def preview(verified, active_tag, run):
    images, containers = snapshot(run)
    if (images, containers) != snapshot(run):
        raise StorageError("Docker storage inventory changed during preview")

    active, rollback = verified.active, verified.rollback
    active_ref = RELEASE_TAG.fullmatch(active_tag) or BUILD_TAG.fullmatch(active_tag)
    if (active_ref is None or active_ref[1] != active.revision
            or active.image not in images or active_tag not in images[active.image].tags
            or images[active.image].revision != active.revision
            or rollback.image not in images or active.rollback_tag not in images[rollback.image].tags
            or images[rollback.image].revision not in (None, "", rollback.revision)):
        raise StorageError("Docker images disagree with the verified active or rollback identity")

    protected = []
    eligible = []
    in_use = set(containers.values())
    for image, references in sorted(images.items()):
        release_tags = {}
        has_build_tag = False
        for tag in references.tags:
            build = BUILD_TAG.fullmatch(tag)
            retained = RETAINED_TAG.fullmatch(tag)
            identity = build or retained or RELEASE_TAG.fullmatch(tag)
            if identity and (not retained or retained[2] == image.split(':', 1)[1]):
                release_tags[tag] = identity[1]
                has_build_tag |= build is not None
        managed_tags = release_tags.keys() | {tag for tag in references.tags if ROLLBACK_TAG.fullmatch(tag)}
        reasons = []
        if image == active.image:
            reasons.append("active")
        if image == rollback.image:
            reasons.append("verified-rollback")
        if image in in_use:
            reasons.append("container-reference")
        if references.tags != managed_tags or any(not BACKEND_DIGEST.fullmatch(ref) for ref in references.digests):
            reasons.append("additional-reference")
        revisions = set(release_tags.values())
        if (len(revisions) != 1 or (has_build_tag and not references.revision)
                or (references.revision and references.revision not in revisions)):
            reasons.append("ambiguous-release")
        entry = {"image": image, "release_tags": sorted(managed_tags)}
        if reasons:
            protected.append({**entry, "reasons": reasons})
        else:
            eligible.append(entry)
    return {"protected_count": len(protected), "eligible_count": len(eligible),
            "protected": protected, "eligible": eligible}
