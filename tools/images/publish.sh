#!/usr/bin/env bash
# Copyright (c) 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.

set -euo pipefail

scripts=$(cd "$(dirname "$0")" && pwd)
project=$GITHUB_WORKSPACE/source/prj
image=$IMAGE_REPOSITORY:$VERSION
authfile=$RUNNER_TEMP/ocir-auth.json
export DEV_ROOT="$GITHUB_WORKSPACE/source"
maven=./mvnw
if [[ "$VERSION" == 14.1.1-0-* ]]; then
  maven="$RUNNER_TEMP/apache-maven-3.6.1/bin/mvn"
fi

case "$1" in
  check)
    actual=$(python3 "$scripts/plan.py" "$project")
    if [[ "$actual" != "$VERSION" ]]; then
      echo "::error::Expected Maven version $VERSION but the checkout contains $actual"
      exit 1
    fi
    # A newly provisioned repository may not have a first manifest yet.
    if ! skopeo list-tags --no-creds "docker://$IMAGE_REPOSITORY" > "$RUNNER_TEMP/tags.json" 2>"$RUNNER_TEMP/registry-error"; then
      cat "$RUNNER_TEMP/registry-error" >&2
      grep -Eiq 'NAME_UNKNOWN|name unknown' "$RUNNER_TEMP/registry-error" || exit 1
      echo '{"Tags":[]}' > "$RUNNER_TEMP/tags.json"
    fi
    build=false
    for suffix in "" $VARIANTS; do
      if ! jq -e --arg tag "$VERSION$suffix" '(.Tags // []) | index($tag) != null' "$RUNNER_TEMP/tags.json" >/dev/null; then
        build=true
      fi
    done
    if [[ "$VERSION" == *-SNAPSHOT ]]; then build=true; fi
    echo "build=$build" >> "$GITHUB_OUTPUT"
    ;;
  build)
    # Historical tags use different image recipes. Keep their POM, assembly,
    # build-images.sh and push-images.sh together and supply only the CI launcher.
    cp "$scripts/run-buildah.sh" "$project/coherence-docker/run-buildah.sh"
    cd "$project"
    args=(-B -DskipTests -Dproject.official=true "-Ddocker.image.name=$image" -Ddocker.image.arch=amd64)
    if [[ " ${VARIANTS} " == *" -java21 "* ]]; then
      python3 "$scripts/download_jdk.py" 21 25
      args+=("-Djava.21.url=file:///run/coherence-jdk21/jdk-21"
             "-Djava.base.url=file:///run/coherence-jdk25/jdk-25")
    fi
    unset JDK_21_DOWNLOAD_TOKEN JDK_25_DOWNLOAD_TOKEN JDK_BASE_DOWNLOAD_TOKEN
    # The tagged 14.1.2 recipe accepts a URL prefix but cannot send a JMS header.
    if [[ "$VERSION" == 14.1.2-0-* ]]; then
      args+=("-Djava.ea.base.url=file:///run/coherence-jdk21/jdk-21")
    fi
    if [[ "$VERSION" == 14.1.1-0-* ]]; then
      archive=apache-maven-3.6.1-bin.tar.gz
      curl --proto '=https' --proto-redir '=https' -fsSL --retry 3 "https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/3.6.1/$archive" -o "$RUNNER_TEMP/$archive"
      checksum=b4880fb7a3d81edd190a029440cdf17f308621af68475a4fe976296e71ff4a4b546dd6d8a58aaafba334d309cc11e638c52808a4b0e818fc0fd544226d952544
      (cd "$RUNNER_TEMP" && echo "$checksum  $archive" | sha512sum --check - && tar xzf "$archive")
      "$maven" "${args[@]}" -Pdocker -pl coherence-docker -am install
    else
      "$maven" "${args[@]}" -P-modules install
      "$maven" "${args[@]}" -Pmodules,-coherence,docker -pl coherence-docker -am install
    fi
    ;;
  push)
    umask 077
    trap 'rm -f "$authfile"' EXIT
    : "${OCIR_USERNAME:?Set COHERENCE_CE_OCIR_USERNAME for the official OCIR repository}"
    : "${OCIR_AUTH_TOKEN:?Set COHERENCE_CE_OCIR_AUTH_TOKEN for the official OCIR repository}"
    printf '%s' "$OCIR_AUTH_TOKEN" | skopeo login --authfile "$authfile" --username "$OCIR_USERNAME" --password-stdin "${IMAGE_REPOSITORY%%/*}"
    unset OCIR_AUTH_TOKEN OCIR_USERNAME
    cd "$project"
    "$maven" -B -DskipTests -Dproject.official=true "-Ddocker.image.name=$image" -Pdocker-push -f coherence-docker/pom.xml install
    ;;
  verify)
    temp=$(mktemp -d)
    trap 'rm -rf "$temp"' EXIT
    for suffix in "" $VARIANTS; do
      ref=$image$suffix
      # Resolve the tag once so both anonymous pulls verify the same index.
      skopeo inspect --no-creds --raw "docker://$ref" > "$temp/index.json"
      digest=$(skopeo manifest-digest "$temp/index.json")
      for arch in amd64 arm64; do
        jq -e --arg arch "$arch" 'any(.manifests[]; .platform.os == "linux" and .platform.architecture == $arch)' "$temp/index.json" >/dev/null
        skopeo --override-os linux --override-arch "$arch" copy --src-no-creds "docker://$IMAGE_REPOSITORY@$digest" "dir:$temp/image"
        skopeo inspect --config "dir:$temp/image" | jq -e --arg arch "$arch" '.os == "linux" and .architecture == $arch' >/dev/null
        rm -rf "$temp/image"
        echo "Verified $ref@$digest for linux/$arch" | tee -a "$GITHUB_STEP_SUMMARY"
      done
    done
    ;;
  *) exit 2 ;;
esac
