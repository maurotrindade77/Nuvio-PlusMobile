#!/usr/bin/env bash
# Host-test sources only. Keep the beta.24 scheduler independent of the candidate.
set -euo pipefail
control=57e076d20a3f1923e2ee5fd15498528b71cbd408
if ! git cat-file -e "$control^{commit}" 2>/dev/null; then
  git fetch --depth=1 --no-tags origin "$control"
fi
sources="$RUNNER_TEMP/home-pair"
mkdir -p "$sources"
git show "$control:composeApp/src/commonMain/kotlin/com/nuvio/app/features/home/HomeRepository.kt" |
  sed 's/object HomeRepository {/object Beta24HomeRepository {/; s/isHomeCatalogStale/isBeta24HomeCatalogStale/g; /internal data class CatalogWindow/d; /internal expect fun catalogWindow/d' > "$sources/Beta24HomeRepository.kt"
cp .github/scripts/HomeComparisonTest.kt "$sources/"
cat > "$RUNNER_TEMP/home-pair.gradle" <<'GRADLE'
gradle.projectsEvaluated {
    def app = gradle.rootProject.project(':composeApp')
    app.kotlin.sourceSets.getByName('androidHostTest').kotlin.srcDir(new File(System.getenv('RUNNER_TEMP'), 'home-pair'))
}
GRADLE
