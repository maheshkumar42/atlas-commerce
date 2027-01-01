#!/bin/bash
# Publishes the container images of the current commit. CI runs it after all tests of a full run.
#
#   IMAGES=ghcr.io/<owner>/atlas scripts/publish-images.sh [--all]
#   IMAGES=ghcr.io/<owner>/atlas scripts/publish-images.sh --main
#
# Every published commit gets a full set of images with its ID as the tag. Only services that changed since
# their last published image are built. The others get one more tag for the image they have.
# "--all" builds everything, to get security updates of Java and Linux.
#
# It fails if an image has a known critical security problem. Otherwise, CI tests the update to this
# version. Only then, it uses "--main" to move that tag to this version.
set -euo pipefail
cd "$(dirname "$0")/.."

: "${IMAGES:?such as ghcr.io/maheshkumar42/atlas}"
grype_image=anchore/grype:v0.124.0
commit=$(git rev-parse HEAD)
services=(gateway core notification-service payment-service fulfillment-service catalog-service inventory-service identity-service)

# The commit from which the published image was built, or nothing if there is no image.
built_from() {
  docker buildx imagetools inspect "$IMAGES-$1:main" --format '{{json .Image}}' 2>/dev/null |
    grep -o '"org.opencontainers.image.revision": *"[0-9a-f]*"' | head -1 | grep -oE '[0-9a-f]{40}' || true
}

scan() {
  # Reads the image from the registry, with the login of this computer.
  docker run --rm --network host --volume "${DOCKER_CONFIG:-$HOME/.docker}/config.json:/config.json:ro" \
    --env DOCKER_CONFIG=/ --env GRYPE_REGISTRY_INSECURE_USE_HTTP="${INSECURE_REGISTRY:-false}" \
    --volume atlas-grype:/db --env GRYPE_DB_CACHE_DIR=/db \
    "$grype_image" --only-fixed --fail-on critical "registry:$1"
}

if [ "${1:-}" = --main ]; then
  for service in "${services[@]}"; do
    docker buildx imagetools create --tag "$IMAGES-$service:main" "$IMAGES-$service:$commit"
  done
  exit
fi

revisions=()
for service in "${services[@]}"; do
  old=$(built_from "$service")
  if [ -n "$old" ] && [ "$old" != "$commit" ] && git merge-base --is-ancestor "$commit" "$old" 2>/dev/null; then
    echo "$old is newer and already published. Nothing to do."
    exit
  fi
  revisions+=("$old")
done

built=()
for index in "${!services[@]}"; do
  service=${services[$index]}
  old=${revisions[$index]}
  image=$IMAGES-$service
  changed=$(scripts/changed-services.sh "$old")
  if [ "${1:-}" != --all ] && [ -n "$old" ] && [[ $changed != *"\"$service\""* ]]; then
    echo "$service: unchanged since $old"
    docker buildx imagetools create --tag "$image:$commit" "$image:main"
  else
    echo "$service: building"
    docker buildx build --pull --push --platform linux/amd64,linux/arm64 --build-arg SERVICE="$service" \
      --label org.opencontainers.image.revision="$commit" \
      --label org.opencontainers.image.source="https://github.com/${GITHUB_REPOSITORY:-maheshkumar42/atlas-commerce}" \
      --sbom=true --provenance=mode=max --tag "$image:$commit" .
    built+=("$service")
  fi
done

for service in ${built[@]+"${built[@]}"}; do
  echo "$service: looking for known security problems"
  scan "$IMAGES-$service:$commit"
done

# Tells CI that there is something to test.
echo "published=true" >>"${GITHUB_OUTPUT:-/dev/null}"
