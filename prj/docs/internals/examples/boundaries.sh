#!/usr/bin/env bash
# Copyright (c) 2000, 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.

set -eo pipefail
jar=${1:?Supply a built coherence JAR}
src=$(dirname "$0")
out=$(mktemp -d)
echo "Logs in $out"
javac -cp "$jar" -d "$out" "$src/ManagementTrace.java" "$src/LeaseWrapTrace.java"
java -cp "$jar:$out" -Dcoherence.cluster="lease-wrap-$(uuidgen)" LeaseWrapTrace
cluster="management-trace-$(uuidgen)"
port=$(python3 -c 'import socket; s = socket.socket(); s.bind(("127.0.0.1", 0)); print(s.getsockname()[1])')
run_member() {
    local member=$1 management=$2
    java -cp "$jar:$out" -Dcoherence.cluster="$cluster" -Dcoherence.clusterport="$port" \
        -Dcoherence.wka=127.0.0.1 -Dcoherence.localhost=127.0.0.1 -Dcoherence.management="$management" \
        -Dcoherence.management.remote=true -Dcoherence.log.level=2 ManagementTrace "$member" "$out" \
        > "$out/$member.log" 2>&1
}
trap 'touch "$out/owner.stop" "$out/manager.stop"' EXIT
for role in manager owner; do
    mode=none
    if [[ "$role" == manager ]]; then mode=all; fi
    run_member "$role" "$mode" &
    for ((i=0; i<150; i++)); do
        if [[ -s "$out/$role" ]]; then break; fi
        sleep 0.2
    done
    [[ -s "$out/$role" ]] || { cat "$out/$role.log"; exit 1; }
done
run_member client none || { cat "$out/client.log"; exit 1; }
touch "$out/manager.stop"
wait
grep -hE 'gateway |^Local |^Delegated ' "$out"/*.log
