#!/usr/bin/env bash
# Host-test sources only. Keep the beta.23 scheduler independent of the candidate.
set -euo pipefail
control=e21f6bbc8c1648a289f1c08f4c53d7d8fe70a417
if ! git cat-file -e "$control^{commit}" 2>/dev/null; then
  git fetch --depth=1 --no-tags origin "$control"
fi
sources="$RUNNER_TEMP/home-pair"
mkdir -p "$sources"
git show "$control:composeApp/src/commonMain/kotlin/com/nuvio/app/features/home/HomeRepository.kt" |
  sed 's/object HomeRepository {/object Beta23HomeRepository {/; s/isHomeCatalogStale/isBeta23HomeCatalogStale/g; /internal data class CatalogWindow/d; /internal expect fun catalogWindow/d' > "$sources/Beta23HomeRepository.kt"
cp .github/scripts/HomeComparisonTest.kt "$sources/"
cat > "$RUNNER_TEMP/home-pair.gradle" <<'GRADLE'
gradle.projectsEvaluated {
    def app = gradle.rootProject.project(':composeApp')
    app.kotlin.sourceSets.getByName('androidHostTest').kotlin.srcDir(new File(System.getenv('RUNNER_TEMP'), 'home-pair'))
}
GRADLE
