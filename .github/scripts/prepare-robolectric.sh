#!/usr/bin/env bash
# Robolectric resolves these SDKs at test time outside Gradle's dependency cache.
set -euo pipefail
base=org/robolectric/android-all-instrumented
while read -r digest path; do
    target="$HOME/.m2/repository/$base/$path"
    mkdir -p "$(dirname "$target")"
    if ! printf '%s  %s\n' "$digest" "$target" | sha512sum --check --status 2>/dev/null; then
        for repository in https://repo.maven.apache.org/maven2 https://maven-central.storage-download.googleapis.com/maven2; do
            if curl -fsSL --connect-timeout 15 --max-time 150 --retry 3 --retry-all-errors \
                "$repository/$base/$path" -o "$target.part" &&
                printf '%s  %s\n' "$digest" "$target.part" | sha512sum --check; then
                mv "$target.part" "$target"
                break
            fi
        done
    fi
    printf '%s  %s\n' "$digest" "$target" | sha512sum --check
    printf '%s' "$digest" > "$target.sha512"
done < .github/scripts/robolectric-sha512.txt
