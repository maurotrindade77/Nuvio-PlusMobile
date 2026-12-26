#!/usr/bin/env bash
# Compila uma instalação paralela ARM64 com certificado descartável.
set -euo pipefail
cd "$(dirname "$0")/.."
umask 077
dir=$(mktemp -d)
label=androidApp/build/generated/trial-label/res/values/strings.xml
restore() {
    if [[ -e "$dir/original" ]]; then
        mv "$dir/original" local.properties
    elif [[ -e "$dir/created" ]]; then
        rm -f local.properties
    fi
    if [[ -e "$dir/strings.xml" ]]; then mv "$dir/strings.xml" "$label"
    elif [[ -e "$dir/label" ]]; then rm -f "$label"
    fi
    rm -rf "$dir"
}
trap restore EXIT
trap 'exit 1' INT TERM
if [[ -f local.properties ]]; then
    cp -p local.properties "$dir/original"
    grep -E '^sdk\.dir=' local.properties > "$dir/trial" || true
else
    touch "$dir/created" "$dir/trial"
fi
python3 scripts/prepare-android-debug-auth.py "$dir/trial"
export CLEAN_SIGNING_PASSWORD
CLEAN_SIGNING_PASSWORD=$(openssl rand -hex 24)
keytool -genkeypair -storetype PKCS12 -keystore "$dir/key.p12" -alias nuvio-arm64 \
  -keyalg RSA -keysize 3072 -validity 10000 -dname 'CN=Nuvio Plus Mobile ARM64 Beta 14 Trial' \
  -storepass:env CLEAN_SIGNING_PASSWORD
keytool -exportcert -keystore "$dir/key.p12" -alias nuvio-arm64 -storepass:env CLEAN_SIGNING_PASSWORD -file "$dir/cert"
cert=$(sha256sum "$dir/cert" | cut -d' ' -f1)
{
    printf '\nINTRODB_API_URL=https://api.introdb.app/\n'
    printf '\nNUVIO_RELEASE_STORE_FILE=%s\n' "$dir/key.p12"
    printf 'NUVIO_RELEASE_STORE_PASSWORD=%s\n' "$CLEAN_SIGNING_PASSWORD"
    printf 'NUVIO_RELEASE_KEY_ALIAS=nuvio-arm64\n'
    printf 'NUVIO_RELEASE_KEY_PASSWORD=%s\n' "$CLEAN_SIGNING_PASSWORD"
} >> "$dir/trial"
unset CLEAN_SIGNING_PASSWORD
mv "$dir/trial" local.properties
mkdir -p "$(dirname "$label")"
if [[ -e "$label" ]]; then cp -p "$label" "$dir/strings.xml"; else touch "$dir/label"; fi
printf '<resources><string name="app_name">Nuvio Plus Mobile Teste • Beta 14</string></resources>\n' > "$label"
export TRIAL_PACKAGE=com.nuvio.plus.performance.beta14
export IMDB_RATINGS_API_BASE_URL=https://seriesgraph.com IMDB_TAPFRAME_API_BASE_URL=https://imdb.tapframe.space
./gradlew :composeApp:testAndroidHostTest :androidApp:assembleFullBenchmark \
  --max-workers=3 --console=plain --no-configuration-cache --continue \
  -Pnuvio.android.distribution=full -Pnuvio.ios.distribution=appstore \
  -Pnuvio.app.versionCode=172 -Pnuvio.app.versionName=1.1.0-beta.14 \
  -Pnuvio.android.performanceTest=true -Pnuvio.android.performanceArm64=true \
  -Pnuvio.android.sideBySide=true "-Pnuvio.android.performanceReferenceCertificate=$cert"
