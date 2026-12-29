#!/usr/bin/env bash
# Host-test sources only. Keep the beta.25 scheduler independent of the candidate.
set -euo pipefail
control=57c8cd26cfbe5a738896f0ef7f2b96183c79fe2e
if ! git cat-file -e "$control^{commit}" 2>/dev/null; then
  git fetch --depth=1 --no-tags origin "$control"
fi
sources="$RUNNER_TEMP/home-pair"
mkdir -p "$sources"
git show "$control:composeApp/src/commonMain/kotlin/com/nuvio/app/features/home/HomeRepository.kt" |
  sed 's/object HomeRepository {/object Beta25HomeRepository {/; s/isHomeCatalogStale/isBeta25HomeCatalogStale/g; /internal data class CatalogWindow/d; /internal expect fun catalogWindow/d' > "$sources/Beta25HomeRepository.kt"
cp .github/scripts/HomeComparisonTest.kt "$sources/"
cat > "$RUNNER_TEMP/home-pair.gradle" <<'GRADLE'
gradle.projectsEvaluated {
    def app = gradle.rootProject.project(':composeApp')
    app.kotlin.sourceSets.getByName('androidHostTest').kotlin.srcDir(new File(System.getenv('RUNNER_TEMP'), 'home-pair'))
}
GRADLE
