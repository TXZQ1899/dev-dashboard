#!/bin/bash
set -euo pipefail
umask 077
export PATH=/usr/local/bin:/usr/bin:/bin

fail() {
    printf '%s\n' "$1" >&2
    exit 1
}

case ${JOB_NAME:-} in
    JDK_21_Jar) ;;
    JDK_21_Jar_TEST|JDK_21_Jar_SIMULATION)
        [[ ${VALIDATED_COMMIT:-} =~ ^[a-f0-9]{40}$ ]] || fail 'Missing validated commit' ;;
    *) fail 'Unexpected Jenkins job' ;;
esac
[[ ${APP_ID:-} =~ ^[1-9][0-9]*$ ]] || fail 'APP_ID must be a registered application ID'
[[ -z ${res_id:-} || $res_id =~ ^[0-9]+$ ]] || fail 'Invalid TheOne resource ID'

catalogs=(/etc/jenkins/jdk21-jar-apps.conf)
test_catalog=/etc/jenkins/jdk21-jar-test-apps.conf
simulation_catalog=/etc/jenkins/jdk21-jar-simulation-apps.conf
if [[ $JOB_NAME == JDK_21_Jar_TEST && -f $test_catalog ]]; then
    catalogs+=("$test_catalog")
elif [[ $JOB_NAME == JDK_21_Jar_SIMULATION && -f $simulation_catalog ]]; then
    catalogs+=("$simulation_catalog")
fi
case ${GIT_URL:-} in
    https://codeup.aliyun.com/*) requested_repo=${GIT_URL#https://codeup.aliyun.com/} ;;
    ssh://git@codeup.aliyun.com:22/*) requested_repo=${GIT_URL#ssh://git@codeup.aliyun.com:22/} ;;
    *) fail 'GIT_URL must be a Codeup repository' ;;
esac
[[ $requested_repo =~ ^[A-Za-z0-9_.-]+(/[A-Za-z0-9_.-]+){1,16}\.git$ ]] ||
    fail 'Invalid Codeup repository'
[[ ${GIT_REF:-} =~ ^refs/(heads|tags)/[A-Za-z0-9][A-Za-z0-9_./-]{0,210}$ ]] ||
    fail 'Invalid Git ref'
entry=$(awk -F'|' -v id="$APP_ID" -v repo="$requested_repo" -v ref="$GIT_REF" '
    $1 == id && $3 == repo && $4 == ref && !seen[$0]++ {print; count++}
    END {if (count != 1) exit 1}
' "${catalogs[@]}") || fail 'Application, repository and Git ref must match one JDK 21 artifact registration'
IFS='|' read -r registered_id name repo approved_ref artifact publish_dir ssh_key <<< "$entry"
[[ $publish_dir =~ ^[a-zA-Z0-9_][a-zA-Z0-9_.-]*(/[a-zA-Z0-9_][a-zA-Z0-9_.-]*)*$ ]] ||
    fail 'Invalid artifact directory'
https_url="https://codeup.aliyun.com/$repo"
ssh_url="ssh://git@codeup.aliyun.com:22/$repo"

case ${1:-} in
    validate)
        printf 'Application %s (%s) will build %s at %s\n' "$name" "$registered_id" "$https_url" "$approved_ref"
        ;;
    checkout)
        [[ -r $ssh_key ]] || fail 'Jenkins cannot read the configured SSH key'
        export GIT_SSH_COMMAND="ssh -F /dev/null -o BatchMode=yes -o ConnectTimeout=8 -o IdentitiesOnly=yes -o StrictHostKeyChecking=yes -o CheckHostIP=no -o UserKnownHostsFile=/var/lib/jenkins/.ssh/known_hosts.codeup -o GlobalKnownHostsFile=/dev/null -i $ssh_key"
        git init --quiet
        git fetch --no-tags --depth=1 "$ssh_url" "$approved_ref"
        git checkout --detach --force FETCH_HEAD
        if [[ $JOB_NAME != JDK_21_Jar ]]; then
            [[ $(git rev-parse --verify 'HEAD^{commit}') == "$VALIDATED_COMMIT" ]] ||
                fail 'Git ref advanced after validation. Submit the deployment again.'
        fi
        git rev-parse HEAD
        ;;
    publish)
        [[ ${BUILD_NUMBER:-} =~ ^[1-9][0-9]*$ ]] || fail 'Invalid Jenkins build number'
        [[ -f $artifact && -s $artifact && ! -L $artifact ]] || fail "Missing expected executable JAR: $artifact"
        commit=$(git rev-parse --verify 'HEAD^{commit}')
        [[ $commit =~ ^[a-f0-9]{40}$ ]] || fail 'Invalid Git commit'
        if [[ $JOB_NAME != JDK_21_Jar ]]; then
            [[ $commit == "$VALIDATED_COMMIT" ]] || fail 'Artifact commit does not match the validated commit'
        fi
        staging=$(mktemp -d)
        trap 'rm -rf -- "$staging"' EXIT
        mkdir "$staging/payload" "$staging/complete"
        jar="${artifact##*/}"
        cp -- "$artifact" "$staging/payload/$jar"
        (cd "$staging/payload" && sha256sum -- "$jar" > SHA256SUMS)
        printf 'APP_ID=%s\nAPP_NAME=%s\nBUILD_NUMBER=%s\nGIT_REF=%s\nGIT_COMMIT=%s\nTHEONE_RESOURCE_ID=%s\n' \
            "$registered_id" "$name" "$BUILD_NUMBER" "$approved_ref" "$commit" "${res_id:-}" > "$staging/complete/READY"
        upload=phoenix-jenkins-upload@10.179.2.153
        options=(--recursive --times --delay-updates --itemize-changes --chmod=D750,F640 --timeout=60
                 --password-file=/var/lib/jenkins/.rsync/phoenix-jdk21-smoke.passwd)
        # The original pilot still reads its resource-scoped Jenkins directories.
        if [[ $JOB_NAME == JDK_21_Jar && -n ${res_id:-} ]]; then
            destination="$upload::Jenkins_jdk21_smoke/$publish_dir/jenkins-${BUILD_NUMBER}-${commit:0:12}/"
            rsync "${options[@]}" "$staging/payload/" "$destination"
            rsync "${options[@]}" "$staging/complete/" "$destination"
        fi
        version_file=/var/lib/jenkins/.rsync/last-jdk21-package-version
        exec 8>"$version_file.lock"
        flock 8
        version=$(TZ=Asia/Shanghai date +%Y%m%d%H%M%S)
        if [[ -f $version_file ]]; then
            read -r previous < "$version_file"
            if [[ $version == "$previous" ]]; then
                sleep 1
                version=$(TZ=Asia/Shanghai date +%Y%m%d%H%M%S)
            fi
            [[ $version > $previous ]] || fail 'Jenkins time moved backwards; package version would collide'
        fi
        printf '%s\n' "$version" > "$version_file.tmp"
        mv -fT -- "$version_file.tmp" "$version_file"
        printf 'PACKAGE_VERSION=%s\n' "$version" >> "$staging/complete/READY"
        if [[ $JOB_NAME != JDK_21_Jar ]]; then
            printf 'JENKINS_JOB=%s\n' "$JOB_NAME" >> "$staging/complete/READY"
        fi
        relative="$publish_dir/$version"
        destination="$upload::Jenkins_jdk21_jar/"
        mkdir -p "$staging/release/$relative"
        mv -- "$staging/payload/$jar" "$staging/payload/SHA256SUMS" "$staging/complete/READY" "$staging/release/$relative/"
        local_release="$staging/release/./$relative"
        rsync "${options[@]}" --relative "$local_release/$jar" "$local_release/SHA256SUMS" "$destination"
        rsync "${options[@]}" --relative "$local_release/READY" "$destination"
        flock -u 8
        printf 'Published %s to %s%s/\n' "$jar" "$destination" "$relative"
        printf 'THEONE_JDK21_PACKAGE_VERSION %s %s\n' "$BUILD_NUMBER" "$version"
        ;;
    *)
        fail 'Expected validate, checkout, or publish'
        ;;
esac
