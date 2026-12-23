#!/bin/bash
set -e
set -a; . ~/workspace/toolchain/proxy.env; set +a
export JAVA_HOME=$HOME/workspace/toolchain/jdk21
export ANDROID_HOME=$HOME/workspace/toolchain/android-sdk
export ANDROID_SDK_ROOT=$ANDROID_HOME
unset http_proxy https_proxy HTTP_PROXY HTTPS_PROXY all_proxy ALL_PROXY
export GRADLE_OPTS="-Djavax.net.ssl.trustStore=$HOME/workspace/toolchain/cacerts -Djavax.net.ssl.trustStorePassword=changeit -Dhttps.proxyHost=$PROXY_HOST -Dhttps.proxyPort=$PROXY_PORT -Dhttps.proxyUser=$PROXY_USER -Dhttps.proxyPassword=$PROXY_PASS -Dhttp.proxyHost=$PROXY_HOST -Dhttp.proxyPort=$PROXY_PORT -Dhttp.proxyUser=$PROXY_USER -Dhttp.proxyPassword=$PROXY_PASS"
export GRADLE_USER_HOME=$HOME/.gradle
cd ~/workspace/muse-command
echo "sdk.dir=$ANDROID_HOME" > local.properties
PASS=$(cat ~/workspace/muse-command-signing/keystore-password.txt)
export MUSECOMMAND_KEYSTORE_PATH=$HOME/workspace/muse-command-signing/musecommand.p12
export MUSECOMMAND_KEYSTORE_PASSWORD="$PASS" MUSECOMMAND_KEY_PASSWORD="$PASS" MUSECOMMAND_KEY_ALIAS=musecommand
~/.gradle/wrapper/dists/gradle-9.6.1-bin/4ticwg1pgcbps2hj28r8so764/gradle-9.6.1/bin/gradle assembleRelease --no-daemon --console=plain $GRADLE_OPTS "$@"
