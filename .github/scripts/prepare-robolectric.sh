#!/usr/bin/env bash
# Robolectric resolves these SDKs at test time outside Gradle's dependency cache.
set -euo pipefail
base=org/robolectric/android-all-instrumented
while read -r digest path; do
    target="$HOME/.m2/repository/$base/$path"
    mkdir -p "$(dirname "$target")"
    if ! printf '%s  %s\n' "$digest" "$target" | sha512sum --check --status 2>/dev/null; then
        # Switch mirrors immediately on rate limiting. curl --retry may sleep for
        # an entire Retry-After window before it even tries the other repository.
        mirror=https://maven-central.storage-download.googleapis.com/maven2
        central=https://repo.maven.apache.org/maven2
        for repository in "$mirror" "$central" "$mirror" "$central"; do
            if curl -fsSL --connect-timeout 15 --max-time 120 --speed-limit 1024 --speed-time 20 \
                "$repository/$base/$path" -o "$target.part" &&
                printf '%s  %s\n' "$digest" "$target.part" | sha512sum --check; then
                mv "$target.part" "$target"
                break
            fi
            echo "::warning title=SDK mirror::Could not verify $path on $repository, switching mirror."
        done
    fi
    printf '%s  %s\n' "$digest" "$target" | sha512sum --check
    printf '%s' "$digest" > "$target.sha512"
done < .github/scripts/robolectric-sha512.txt
