#!/bin/sh
# Resolver retries start only after the wrapper has fetched and verified Maven.
set -eu
for delay in 15 45 90 stop; do
    if output=$(./mvnw --version 2>&1); then
        printf '%s\n' "$output"
        exit 0
    else
        status=$?
    fi
    printf '%s\n' "$output" >&2
    case "$output" in
        *"HTTP response code: 429 for URL:"*) ;;
        *) exit "$status" ;;
    esac
    if [ "$delay" = stop ]; then
        exit "$status"
    fi
    echo "Maven distribution download rate limited. Retrying in ${delay}s." >&2
    sleep "$delay"
done
