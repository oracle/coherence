#!/usr/bin/env bash
# Copyright (c) 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.

# The tagged POM invokes this launcher with sh on both Maven lifecycle bindings.
case "${BASH_VERSION:-}" in
  '') exec bash "$0" "$@" ;;
  *) : ;;
esac
set -euo pipefail

module=$(cd "$(dirname "$0")" && pwd)
[[ "$IMAGE_NAME" == "phx.ocir.io/odx-stateservice/coherence-ce:$COHERENCE_VERSION" ]]
options=(--rm --privileged --entrypoint /bin/bash
         -v "$module:/recipe:ro" -v ce-image-store:/var/lib/containers)
# The oldest recipe exchanges its architecture images through the local daemon.
if [[ "$COHERENCE_VERSION" == 14.1.1-0-* ]]; then
  options+=(-e NO_DAEMON=false -v /var/run/docker.sock:/var/run/docker.sock)
else
  options+=(-e NO_DAEMON=true)
fi
config=$RUNNER_TEMP/ce-registries.conf
printf 'unqualified-search-registries = []\n[[registry]]\nlocation = "docker.io"\nblocked = true\n' > "$config"
options+=(-v "$config:/etc/containers/registries.conf:ro")
for name in IMAGE_NAME IMAGE_ARCH COHERENCE_VERSION NO_GRAAL JAVA_BASE_URL JAVA_21_URL JAVA_EA_BASE_URL \
            AMD_BASE_IMAGE ARM_BASE_IMAGE AMD_BASE_IMAGE_17 ARM_BASE_IMAGE_17 AMD_BASE_IMAGE_21 ARM_BASE_IMAGE_21 \
            GRAAL_AMD_BASE_IMAGE GRAAL_ARM_BASE_IMAGE MAIN_CLASS PORT_EXTEND PORT_CONCURRENT_EXTEND PORT_GRPC \
            PORT_HEALTH PORT_MANAGEMENT PORT_METRICS PROJECT_VENDOR PROJECT_URL PROJECT_DESCRIPTION P4_CHANGELIST; do
  options+=(-e "$name")
done
case "$1" in
  BUILD)
    script=build-images.sh
    if [[ "${JAVA_EA_BASE_URL:-}" == file:///run/coherence-jdk21/* || "${JAVA_21_URL:-}" == file:///run/coherence-jdk21/* ]]; then
      options+=(--mount "type=bind,src=$RUNNER_TEMP/coherence-jdk21,dst=/run/coherence-jdk21,readonly")
    fi
    if [[ "${JAVA_BASE_URL:-}" == file:///run/coherence-jdk25/* ]]; then
      options+=(--mount "type=bind,src=$RUNNER_TEMP/coherence-jdk25,dst=/run/coherence-jdk25,readonly")
    fi
    ;;
  PUSH)
    script=push-images.sh
    options+=(-v "$RUNNER_TEMP/ocir-auth.json:/run/ocir-auth.json:ro" -e REGISTRY_AUTH_FILE=/run/ocir-auth.json)
    ;;
  *) exit 2 ;;
esac
# Historical recipes enable xtrace and some accept a JDK download token.
exec docker run "${options[@]}" quay.io/buildah/stable:v1.37.1 -ec '
  exec 9>/dev/null
  export BASH_XTRACEFD=9
  exec bash -e "/recipe/$1"
' bash "$script"
