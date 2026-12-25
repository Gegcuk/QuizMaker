#!/usr/bin/env bash
# Report the revision of the running production backend from read-only Docker metadata.
set -euo pipefail

fail() {
  printf 'Could not verify the active backend release: %s\n' "$1" >&2
  exit 1
}

route=/etc/nginx/quizmaker/backend-active.conf
if [[ -e "$route" || -L "$route" ]]; then
  contents=$(cat -- "$route" 2>/dev/null) || fail 'Managed upstream is unavailable.'
  case "$contents" in
    'server 127.0.0.1:8080;') port=8080 ;;
    'server 127.0.0.1:18080;') port=18080 ;;
    *) fail 'Managed upstream is invalid.' ;;
  esac
  inventory=$(docker ps --no-trunc --format '{{.ID}} {{.Ports}}' 2>/dev/null) || fail 'Docker port inventory failed.'
  container=$(awk -v port="$port" '$0 ~ "[ ,]127\\.0\\.0\\.1:" port "->8080/tcp([, ]|$)" {print $1}' <<< "$inventory")
else
  # Preserve read-only discovery of the original single-container installation.
  service_ids=$(docker ps --quiet --no-trunc \
    --filter label=com.docker.compose.service=quizmaker-backend \
    --filter label=com.docker.compose.oneoff=False 2>/dev/null) || fail 'Docker service inventory failed.'
  published_ids=$(docker ps --no-trunc --format '{{.ID}} {{.Ports}}' 2>/dev/null \
    | awk '/:8080->[0-9]+\/tcp([, ]|$)/ {print $1}') || fail 'Docker port inventory failed.'
  container=$(printf '%s\n' "$service_ids" "$published_ids" | sed '/^$/d' | sort -u)
  if [[ -z "$container" ]]; then
    printf 'QUIZMAKER_ACTIVE_RELEASE=none\n'
    exit 0
  fi
fi
[[ "$container" =~ ^[a-f0-9]{64}$ ]] || fail 'Expected one running backend container.'

identity=$(docker container inspect --format '{{.State.Running}} {{.Image}} {{.Config.Image}}' "$container" 2>/dev/null) \
  || fail 'Could not inspect the running container.'
read -r running image_id image_ref extra <<< "$identity"
[[ "$running" == true && "$image_id" =~ ^sha256:[a-f0-9]{64}$ && -z "$extra" ]] \
  || fail 'Invalid running container identity.'

release_ref='^quizmaker-backend:([a-f0-9]{40})$'
build_ref='^quizmaker-backend:build-([a-f0-9]{40})-[0-9]+-[0-9]+$'
configured_revision=''
managed_build=false
if [[ "$image_ref" =~ $release_ref ]]; then
  configured_revision=${BASH_REMATCH[1]}
elif [[ "$image_ref" =~ $build_ref ]]; then
  configured_revision=${BASH_REMATCH[1]}
  managed_build=true
elif [[ ! "$image_ref" =~ ^quizmaker-backend:rollback-([a-f0-9]{12}|[a-f0-9]{40})$ ]]; then
  fail 'The running container does not use a managed backend image.'
fi

revision=$(docker image inspect --format '{{if .Config.Labels}}{{index .Config.Labels "org.opencontainers.image.revision"}}{{end}}' \
  "$image_id" 2>/dev/null) || fail 'Could not inspect the running image.'
if [[ -z "$revision" ]]; then
  [[ "$managed_build" == false ]] || fail 'The managed build has no verified release SHA.'
  # Images created before the revision label can retain original SHA tags alongside rollback tags.
  tags=$(docker image inspect --format '{{range .RepoTags}}{{println .}}{{end}}' "$image_id" 2>/dev/null) \
    || fail 'Could not inspect release tags on the running image.'
  while IFS= read -r tag; do
    if [[ "$tag" =~ $release_ref ]]; then
      tag_revision=${BASH_REMATCH[1]}
      if [[ -z "$configured_revision" || "$tag_revision" == "$configured_revision" ]]; then
        [[ -z "$revision" ]] || fail 'The rollback image has multiple original release tags.'
        revision=$tag_revision
      fi
    fi
  done <<< "$tags"
fi
[[ "$revision" =~ ^[a-f0-9]{40}$ ]] || fail 'The running image has no verified release SHA.'
[[ -z "$configured_revision" || "$revision" == "$configured_revision" ]] \
  || fail 'The running image revision disagrees with its configured release tag.'
printf 'QUIZMAKER_ACTIVE_RELEASE=%s\n' "$revision"
