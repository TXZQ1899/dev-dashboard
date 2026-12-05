#!/bin/bash
set -euo pipefail
[[ $EUID == 0 && $# == 1 ]]
archive="/var/lib/jenkins/jobs/JDK_21_Jar/builds/14/archive/phoenix-order/phoenix-order-web/target/phoenix-order-web-exec.jar"
checksum="ab7b5290b68ffcd44e2ba27ab7d06397b3df213f49cca89b1b1b78f979e99456"
printf "%s  %s\n" "$checksum" "$archive" | sha256sum -c --status
jdk=/opt/jdk-21/bin
base=/opt/theone-test/phoenix-order-jdk21
work=$(mktemp -d "$base/.compat.XXXXXX")
trap 'rm -rf -- "$work"' EXIT
mkdir -p "$work/classes/META-INF"
for artifact in context beans core; do
    entry=$(unzip -Z -1 "$archive" | awk -v lib="$artifact" '$0 ~ "^BOOT-INF/lib/spring-"lib"-[0-9][^/]*\\.jar$"')
    [[ -n $entry && $entry != *$'\n'* ]]
    unzip -p "$archive" "$entry" > "$work/$artifact.jar"
done
"$jdk/javac" --release 21 -cp "$work/*" -d "$work/classes" "$1"
printf '%s\n' 'org.springframework.context.ApplicationContextInitializer=theone.phoenixorder.test.DisableWarRegistration' >"$work/classes/META-INF/spring.factories"
"$jdk/jar" --create --file "$work/phoenix-order-test-compat.jar" -C "$work/classes" .
chown root:phoenixorder "$work/phoenix-order-test-compat.jar"
chmod 0440 "$work/phoenix-order-test-compat.jar"
mv -T "$work/phoenix-order-test-compat.jar" "$base/phoenix-order-test-compat.jar"
