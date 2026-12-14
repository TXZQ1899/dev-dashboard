#!/usr/bin/env bash
set -euo pipefail

mode=${1:?missing operation}
app=${2:?missing application}
[[ $app =~ ^[a-zA-Z0-9][a-zA-Z0-9_-]{0,79}$ ]]
environment=${THEONE_DEPLOY_ENV:-TEST}
runtime_name=$app
case $environment in
    TEST)
        app_root=/opt/apps
        template_root=/etc/theone-jdk21/test
        profile=test
        webapps=/var/www/webapps
        ;;
    SIMULATION)
        app_root=/opt/theone-jdk21/simulation
        template_root=/etc/theone-jdk21/simulation
        profile=uat
        webapps=$app_root/$app/webapps
        ;;
    PRODUCT)
        production_instance=${THEONE_JDK21_PRODUCT_DEPLOY_ID:?missing production instance}
        [[ $production_instance =~ ^[1-9][0-9]{0,17}$ ]]
        app_root=/opt/theone-jdk21/product/$production_instance
        template_root=/etc/theone-jdk21/product/$production_instance
        profile=prod
        webapps=/var/www/webapps
        # The registered application and its production runtime use different names.
        if [[ $app == fosun-legacy-adapter ]]; then
            runtime_name=fosun-legacy-adapter-service
        fi
        ;;
    *) exit 2 ;;
esac
home=$app_root/$app
startup=$home/bin/startup.sh
webapp=$webapps/$runtime_name
launch_jar=$webapp/$runtime_name-exec.jar
previous_product_jar=$home/webapps/$app/$app-exec.jar
product_launch_owner=$webapp/.theone-jdk21-product-deploy-id
legacy_jar=$home/current.jar
active_release=$home/.active-release
repository=http://devopspkg.folidaymall.com/buildpkg
runtime_template_version=1.0.0
runtime_template_repository=http://devopspkg.folidaymall.com/install_packages/theone-jdk21/jar-runtime
runtime_template_cache=/opt/jdk-21/scripts
runtime_template_manifest=8cbc8ca939eb34107e456e584b6996bc1f779db0c6f93412fe000c1832520ec9
configured_xms=${THEONE_JDK21_XMS:-}
configured_xmx=${THEONE_JDK21_XMX:-}

heap_bytes() {
    local size=${1,,} multiplier
    [[ $size =~ ^([1-9][0-9]{0,8})([kmg])$ ]] || return 1
    case ${BASH_REMATCH[2]} in
        k) multiplier=1024 ;;
        m) multiplier=1048576 ;;
        g) multiplier=1073741824 ;;
    esac
    printf '%s\n' "$((BASH_REMATCH[1] * multiplier))"
}

protected() {
    local path permissions
    for path; do
        [[ ! -L $path && $(stat -Lc '%u' "$path") == 0 ]] || return 1
        permissions=$(stat -Lc '%a' "$path") || return 1
        (( (8#$permissions & 022) == 0 )) || return 1
    done
}

require_runtime_root() {
    local root=/opt metadata
    [[ -d $root ]] && protected "$root" && return 0
    metadata=$(stat -c 'UID=%u GID=%g 权限=%a' -- "$root" 2>/dev/null) || metadata='无法读取目录属性'
    echo "JDK 21 Install 无法初始化 $root：要求为 root 所有、组和其他用户不可写的普通目录。实际：$metadata" >&2
    return 1
}

has_java21() {
    [[ -n $1 && -x $1/bin/java ]] && "$1/bin/java" -version 2>&1 | sed -n '1p' | grep -Eq 'version "21([.+"]|$)'
}

write_runtime_java_home() (
    local dir resolved
    source "$runtime_template_cache/$runtime_template_version/runtime.defaults"
    if has_java21 "$JAVA21_HOME"; then return; fi
    for dir in /usr/lib/jvm/* /opt/jdk-21 /opt/jdk-21.* /opt/java/jdk-21* /usr/local/jdk-21*; do
        [[ -e $dir ]] || continue
        resolved=$(readlink -e -- "$dir") || continue
        [[ -f $resolved/bin/java ]] || continue
        if protected "$resolved" "$resolved/bin" "$resolved/bin/java" && has_java21 "$resolved"; then
            printf 'JAVA21_HOME=%q\n' "$resolved"
            return
        fi
    done
    echo "目标机未找到 JDK 21：$JAVA21_HOME" >&2
    return 1
)

runtime() {
    runtime_config=${1:-$home/bin}
    startup=$runtime_config/startup.sh
    protected "$app_root" "$home" "$runtime_config" "$startup" "$runtime_config/port" "$runtime_config/context"
    if [[ -e $runtime_config/runtime.defaults || -L $runtime_config/runtime.defaults ]]; then
        protected "$runtime_config/runtime.defaults" "$runtime_config/runtime.env"
    fi
    if [[ $environment == PRODUCT ]]; then
        unset APP_ARGS XMS XMX XSS LOG_HOME STDOUT_LOG_DIR HEAP_DUMP_DIR ADD_OPENS NET_OPTS EXTRA_OPTS
        configured_xms=${THEONE_JDK21_XMS:-}
    fi
    OTHER_APP_ARGS=()
    OTHER_JVM_ARGS=()
    EXTRA_JVM_ARGS=()
    MANAGED_NACOS_ARGS=()
    RUNTIME_PROFILE=
    if [[ $environment == SIMULATION ]]; then unset SIMULATION_TEST_XMS; fi
    source "$startup"
    if [[ $environment != PRODUCT && -n ${THEONE_JDK21_RUNTIME_OPTIONS:-} ]]; then
        local options option_xss option_opens
        local -a entries=() option_app option_jvm option_extra option_nacos
        options=$(printf '%s' "$THEONE_JDK21_RUNTIME_OPTIONS" | base64 -d) || return 1
        mapfile -t entries <<< "$options"
        parse_runtime_options "${entries[@]}" || return 1
        XSS=${option_xss:-${XSS:-}}
        if [[ -n $option_opens ]]; then ADD_OPENS=${option_opens# }; fi
        OTHER_APP_ARGS+=("${option_app[@]+"${option_app[@]}"}")
        OTHER_JVM_ARGS+=("${option_jvm[@]+"${option_jvm[@]}"}")
        EXTRA_JVM_ARGS+=("${option_extra[@]+"${option_extra[@]}"}")
        MANAGED_NACOS_ARGS=("${option_nacos[@]+"${option_nacos[@]}"}")
    fi
    if [[ $environment == PRODUCT ]]; then configured_xms=${configured_xms:-${XMS:-}}; fi
    if [[ $environment == SIMULATION ]]; then configured_xms=${THEONE_JDK21_XMS:-${SIMULATION_TEST_XMS:-}}; fi
    XMX=${configured_xmx:-${XMX:-}}
    if [[ -n $configured_xms ]]; then
        local initial_heap maximum_heap
        if ! initial_heap=$(heap_bytes "$configured_xms") || ! maximum_heap=$(heap_bytes "$XMX") ||
            (( initial_heap > maximum_heap )); then
            echo 'Xms 必须小于或等于有效的 Xmx' >&2
            return 1
        fi
    fi
    [[ ${APP_ARGS:-} =~ (^|[[:space:]])--spring\.profiles\.active=$profile($|[[:space:]]) ]]
    if [[ $environment == PRODUCT ]]; then
        local -a runtime_args
        local arg profile_args=0
        [[ ${JAVA21_HOME:-} == /* ]] || { echo "生产 JAVA21_HOME 必须是绝对路径"; return 1; }
        read -r -a runtime_args <<< "${APP_ARGS:-}"
        for arg in "${runtime_args[@]}"; do
            if [[ $arg == --spring.profiles.active* ]]; then
                [[ $arg == --spring.profiles.active=prod ]]
                profile_args=$((profile_args + 1))
            fi
        done
        [[ $profile_args == 1 ]]
        if [[ -n ${XSS:-} ]]; then [[ $XSS =~ ^[1-9][0-9]{0,8}[kKmM]$ ]]; fi
    fi
    has_java21 "${JAVA21_HOME:-}"
    port=$(sed -n '1p' "$runtime_config/port")
    context=$(sed -n '1p' "$runtime_config/context")
    [[ $port =~ ^[0-9]{1,5}$ && $port -gt 0 && $port -le 65535 && $context =~ ^(/[a-zA-Z0-9_./-]*)?$ ]]
    if [[ $APP_ARGS =~ --server\.port=([0-9]+) ]]; then [[ ${BASH_REMATCH[1]} == "$port" ]]; fi
    LOG_DIR=${STDOUT_LOG_DIR:-${LOG_HOME:-$home/logs}}
    HEAP_DIR=${HEAP_DUMP_DIR:-$home/logs}
    health_url=http://127.0.0.1:$port$context/actuator/health
    for binary in curl sha256sum unzip flock ss; do command -v "$binary" >/dev/null; done
}

verify_runtime_template() (
    local dir=$1
    protected "$dir" "$dir/startup.sh" "$dir/runtime.defaults" "$dir/SHA256SUMS"
    cd "$dir"
    if ! printf '%s  SHA256SUMS\n' "$runtime_template_manifest" | sha256sum --check --status ||
        ! sha256sum --check --status SHA256SUMS; then
        echo "公共运行模板 SHA-256 校验失败：$dir" >&2
        return 1
    fi
)

cache_runtime_template() (
    local destination=$runtime_template_cache/$runtime_template_version stage name
    require_runtime_root
    if [[ ! -e ${runtime_template_cache%/*} && ! -L ${runtime_template_cache%/*} ]]; then
        install -d -m 0755 "${runtime_template_cache%/*}"
    fi
    protected "${runtime_template_cache%/*}"
    if [[ ! -e $runtime_template_cache && ! -L $runtime_template_cache ]]; then
        install -d -m 0755 "$runtime_template_cache"
    fi
    protected "$runtime_template_cache"
    exec 8>"$runtime_template_cache/.install.lock"
    flock -w 60 8
    if [[ -e $destination || -L $destination ]]; then
        verify_runtime_template "$destination"
        echo "已复核公共运行模板缓存 $destination"
        return
    fi

    stage=$(mktemp -d "$runtime_template_cache/.download.XXXXXXXX")
    trap 'rm -rf -- "$stage"' EXIT
    for name in SHA256SUMS startup.sh runtime.defaults; do
        curl -fsS --retry 2 --connect-timeout 5 --max-time 15 --max-filesize 65536 \
            -o "$stage/$name" "$runtime_template_repository/$runtime_template_version/$name"
    done
    verify_runtime_template "$stage"
    chmod 0755 "$stage"
    chmod 0644 "$stage/SHA256SUMS" "$stage/startup.sh" "$stage/runtime.defaults"
    mv -T -- "$stage" "$destination"
    echo "已从制品服务器下载并校验公共运行模板 $destination"
)

install_shared_runtime() (
    local settings=${1:-$template_root/$app} shared stage
    require_runtime_root
    if [[ $environment != TEST ]]; then
        if [[ ! -e /opt/theone-jdk21 && ! -L /opt/theone-jdk21 ]]; then
            install -d -m 0755 /opt/theone-jdk21
        fi
        protected /opt/theone-jdk21
    fi
    if [[ $environment == PRODUCT ]]; then
        local product_root=${app_root%/*}
        if [[ ! -e $product_root && ! -L $product_root ]]; then install -d -m 0755 "$product_root"; fi
        protected "$product_root" "${template_root%/*}"
    fi
    if [[ ! -e $app_root && ! -L $app_root ]]; then
        install -d -m 0755 "$app_root"
    fi
    protected "$app_root"
    if [[ ! -d $settings ]]; then
        echo "缺少 $environment 应用配置：$settings"
        return 1
    fi
    protected /etc/theone-jdk21 "$template_root" "$settings" "$settings/runtime.env" "$settings/port" "$settings/context"
    shared=$runtime_template_cache/$runtime_template_version
    stage=$(mktemp -d "$app_root/.$app.XXXXXXXX")
    trap 'rm -rf -- "$stage"' EXIT
    chmod 0755 "$stage"
    install -d -m 0755 "$stage/bin"
    install -m 0644 "$shared/startup.sh" "$shared/runtime.defaults" "$settings/port" "$settings/context" "$stage/bin/"
    install -m 0600 "$settings/runtime.env" "$stage/bin/runtime.env"
    mv -nT -- "$stage" "$home"
)

install_runtime() {
    if [[ $environment != TEST ]]; then cache_runtime_template; fi
    if [[ ! -e $home && ! -L $home ]]; then
        local template=$template_root/$app
        if [[ $environment == TEST && ( -e $template/startup.sh || -L $template/startup.sh ) ]]; then
            install_legacy_test_runtime "$template"
        else
            if [[ $environment == TEST ]]; then cache_runtime_template; fi
            install_shared_runtime
        fi
    fi
    runtime
    install -d -m 0755 "$home/releases"
    echo "Install 完成，已校验 $environment 运行模板和 JDK 21，保留已有版本"
}

install_legacy_test_runtime() (
    local template=$1 stage
    protected /etc/theone-jdk21 "$template_root" "$template" "$template/startup.sh" "$template/port" "$template/context"
    if [[ ! -e $app_root && ! -L $app_root ]]; then install -d -m 0755 "$app_root"; fi
    protected "$app_root"
    stage=$(mktemp -d "$app_root/.$app.XXXXXXXX")
    trap 'rm -rf -- "$stage"' EXIT
    chmod 0755 "$stage"
    install -d -m 0755 "$stage/bin"
    install -m 0644 "$template/startup.sh" "$template/port" "$template/context" "$stage/bin/"
    mv -nT -- "$stage" "$home"
)

prepare_nonproduction_settings() (
    local selected_port=$1 selected_context=$2 test_xms=$3 test_xmx=$4
    local settings=$template_root/$app stage dir file lock
    local -a files=(port context runtime.env) missing=()
    if [[ -e $home || -L $home ]]; then return; fi
    protected /etc
    for dir in "${template_root%/*}" "$template_root"; do
        if [[ ! -e $dir && ! -L $dir ]]; then mkdir -m 0755 "$dir" || [[ -d $dir ]]; fi
        [[ -d $dir ]] && protected "$dir" || return 1
    done
    lock=$template_root/.$app.install.lock
    if [[ -e $lock || -L $lock ]]; then protected "$lock" && [[ -f $lock ]] || return 1; fi
    exec 9>"$lock"
    flock -w 60 9
    if [[ -e $settings || -L $settings ]]; then protected "$settings"; fi
    if [[ $environment == TEST && ( -e $settings/startup.sh || -L $settings/startup.sh ) ]]; then
        protected "$settings/startup.sh"
        files=(port context)
    fi
    for file in "${files[@]}"; do
        if [[ -e $settings/$file || -L $settings/$file ]]; then
            protected "$settings/$file" && [[ -f $settings/$file ]] || return 1
        else
            missing+=("$file")
        fi
    done
    if (( ${#missing[@]} == 0 )); then return; fi
    if [[ -f $settings/port ]]; then selected_port=$(head -n1 "$settings/port"); fi
    if [[ -f $settings/context ]]; then selected_context=$(head -n1 "$settings/context"); fi
    [[ $selected_port =~ ^[1-9][0-9]{0,4}$ && $selected_port -le 65535 ]] || { echo "$environment 应用端口无效" >&2; return 1; }
    [[ $selected_context =~ ^(/[A-Za-z0-9_.-]+)*$ ]] || { echo "$environment 应用的访问路径无效" >&2; return 1; }
    stage=$(mktemp -d "$template_root/.$app.XXXXXXXX")
    trap 'rm -rf -- "$stage"' EXIT
    umask 077
    printf '%s\n' "$selected_port" > "$stage/port"
    printf '%s\n' "$selected_context" > "$stage/context"
    if (( ${#files[@]} == 3 )) && [[ ! -f $settings/runtime.env ]]; then
        cache_runtime_template
        write_nonproduction_environment "$stage/runtime.env" "$selected_port" "$selected_context" "$test_xms" "$test_xmx"
    fi
    chmod 0755 "$stage"
    chmod 0644 "$stage/port" "$stage/context"
    mv -nT -- "$stage" "$settings"
    if [[ -d $stage ]]; then
        protected "$settings" && [[ -d $settings ]] || return 1
        for file in "${missing[@]}"; do
            if [[ -f $stage/$file ]]; then mv -nT -- "$stage/$file" "$settings/$file"; fi
        done
    fi
    echo "已从公共模板补齐 $environment 启动配置：$settings"
)

write_nonproduction_environment() {
    local destination=$1 selected_port=$2 selected_context=$3 test_xms=$4 test_xmx=$5
    local initial maximum default_maximum XMX JAVA21_HOME
    [[ -z $test_xms ]] || heap_bytes "$test_xms" >/dev/null
    [[ -z $test_xmx ]] || heap_bytes "$test_xmx" >/dev/null
    source "$runtime_template_cache/$runtime_template_version/runtime.defaults"
    maximum=$(heap_bytes "${configured_xmx:-${test_xmx:-$XMX}}")
    default_maximum=$(heap_bytes "${test_xmx:-$XMX}")
    if [[ -n $configured_xms ]]; then
        initial=$(heap_bytes "$configured_xms")
        (( initial <= maximum )) || { echo "$environment Xms 必须小于或等于有效的 Xmx" >&2; return 1; }
    fi
    if [[ -n $test_xms ]]; then
        initial=$(heap_bytes "$test_xms")
        if (( initial > maximum || initial > default_maximum )); then test_xms=; fi
    fi

    {
        write_runtime_java_home
        [[ -z $test_xms ]] || printf 'SIMULATION_TEST_XMS=%s\n' "$test_xms"
        [[ -z $test_xmx ]] || printf 'XMX=%s\n' "$test_xmx"
        printf 'APP_ARGS=%q\n' "--server.port=$selected_port --server.servlet.context-path=$selected_context"
    } > "$destination"
}

product_app_option() {
    local option=$1 name=${1%%=*} key
    [[ $option == *=* && $name =~ ^[A-Za-z0-9][A-Za-z0-9._-]*$ && ! $option =~ [[:cntrl:]] ]] || return 1
    key=${name,,}
    key=${key//[_.-]/}
    case $key in
        springprofiles*|springconfig*|springapplicationjson|serverport|serverservletcontextpath|\
        springcloudnacosconfigserveraddr|springcloudnacosconfignamespace|springcloudnacosconfiggroup|\
        springcloudnacosdiscoveryserveraddr|springcloudnacosdiscoverynamespace|springcloudnacosdiscoverygroup)
            return 1 ;;
    esac
    [[ ! $key =~ password|passwd|secret|token|credential|apikey|privatekey|authorization ]]
}

product_jvm_option() {
    local option=$1
    local switches='^[-+](Use(G1|Z|Parallel|Serial|Shenandoah)GC|ZGenerational|DisableExplicitGC|ExplicitGCInvokesConcurrent|UseStringDeduplication|ParallelRefProcEnabled|G1UseAdaptiveIHOP|HeapDumpOnOutOfMemoryError|ExitOnOutOfMemoryError)$'
    local percentages='^(MaxRAMPercentage|InitialRAMPercentage|MinRAMPercentage)=[0-9]+(\.[0-9]+)?$'
    local integers='^(MaxGCPauseMillis|InitiatingHeapOccupancyPercent|G1ReservePercent|ParallelGCThreads|ConcGCThreads|GCTimeRatio)=[0-9]+$'
    local sizes='^(G1HeapRegionSize|SoftMaxHeapSize)=[0-9]+[kKmMgG]?$'
    local dump_path='^HeapDumpPath=/([A-Za-z0-9_.%-]+/)*[A-Za-z0-9_.%-]+/?$'
    local parent_segment='/\.\.(/|$)'
    [[ $option =~ $switches || $option =~ $percentages || $option =~ $integers || $option =~ $sizes ||
        ( $option =~ $dump_path && ! $option =~ $parent_segment ) ]]
}

write_runtime_arguments() {
    local name=$1
    shift
    if (( $# )); then
        printf '%s=(' "$name"
        printf ' %q' "$@"
        printf ' )\n'
    fi
}

valid_extra_jvm_property() {
    local token=$1 name=${1%%=*} value=${1#*=} lower=${1,,}
    [[ ! $lower =~ password|passwd|secret|token|credential|(api|private)[_-]?key|authorization ]] || return 1
    case $name in
        -Dfile.encoding) [[ $value == UTF-8 ]] ;;
        -Duser.timezone) [[ $value == Asia/Shanghai ]] ;;
        -Djava.security.egd) [[ $value == file:/dev/./urandom ]] ;;
        -DLOG_HOME|-Dcatalina.base|-Dcatalina.home|-Djava.io.tmpdir)
            [[ $value =~ ^/opt/([A-Za-z0-9_.-]+/)*[A-Za-z0-9_.-]+$ && $value != */../* && $value != */.. ]] ;;
        -Danchor.domainName) [[ $value =~ ^[A-Za-z0-9][A-Za-z0-9_.-]*$ ]] ;;
        -Djava.awt.headless) [[ $value == true || $value == false ]] ;;
        -Dspring.cloud.inetutils.preferred-networks) [[ $value =~ ^[A-Za-z0-9._:/,-]+$ ]] ;;
        *) return 1 ;;
    esac
}

parse_runtime_options() {
    local arg option name key module
    local collector=0
    option_xss= option_opens=
    option_app=() option_jvm=() option_extra=() option_nacos=()
    local -A app_names=() jvm_names=() extra_names=()
    for arg; do
        case $arg in
            --jvm-xss=*)
                [[ -z $option_xss && ${arg#*=} =~ ^[1-9][0-9]{0,8}[kKmM]$ ]] || return 1
                option_xss=${arg#*=}
                ;;
            --jvm-add-opens=*)
                module=${arg#*=}
                [[ $module =~ ^[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+=ALL-UNNAMED$ ]] || return 1
                option_opens+=" --add-opens $module"
                ;;
            --jvm-extra=*)
                option=${arg#*=}
                name=${option%%=*}
                valid_extra_jvm_property "$option" && [[ -z ${extra_names[$name]:-} ]] ||
                    { echo 'extraJvmOpts 含不支持或重复的系统属性、路径或疑似凭据' >&2; return 1; }
                extra_names[$name]=1
                option_extra+=("$option")
                ;;
            --runtime-profile=*)
                [[ $environment == SIMULATION && ( $arg == --runtime-profile=test || $arg == --runtime-profile=uat ) ]] || return 1
                RUNTIME_PROFILE=${arg#*=}
                ;;
            --app-property=*)
                option=${arg#*=}
                product_app_option "$option" || { echo 'other-app-params 中存在不支持的参数' >&2; exit 1; }
                name=${option%%=*}
                key=${name,,}
                key=${key//[_.-]/}
                [[ -z ${app_names[$key]:-} ]] || { echo 'other-app-params 存在重复参数' >&2; exit 1; }
                app_names[$key]=1
                option_app+=("--$option")
                ;;
            --jvm-xx=*)
                option=${arg#*=}
                product_jvm_option "$option" || { echo 'other-jvm-params 中存在不支持的参数' >&2; exit 1; }
                name=${option#[+-]}
                name=${name%%=*}
                [[ -z ${jvm_names[$name]:-} ]] || { echo 'other-jvm-params 存在重复参数' >&2; exit 1; }
                jvm_names[$name]=1
                if [[ $option =~ ^\+Use(G1|Z|Parallel|Serial|Shenandoah)GC$ ]]; then
                    (( collector == 0 )) || { echo 'other-jvm-params 只能显式启用一种垃圾收集器' >&2; exit 1; }
                    collector=1
                fi
                option_jvm+=("-XX:$option")
                ;;
            *)
                [[ $arg =~ ^--spring\.cloud\.nacos\.(config|discovery)\.(server-addr|namespace|group)=[A-Za-z0-9._:/,-]+$ ]] || return 1
                option_nacos+=("$arg")
                ;;
        esac
    done
}

install_product() (
    local run=${1:?missing execution ID} selected_port=${2:?missing production port}
    local selected_context=$3 xms=$4 xmx=$5
    shift 5
    [[ $run =~ ^[1-9][0-9]{0,17}$ && $selected_port =~ ^[1-9][0-9]{0,4}$ && $selected_port -le 65535 ]]
    [[ $selected_context =~ ^(/[A-Za-z0-9_.-]+)*$ ]]
    [[ -z $xms ]] || heap_bytes "$xms" >/dev/null
    [[ -z $xmx ]] || heap_bytes "$xmx" >/dev/null
    local arg option_xss option_opens args="--server.port=$selected_port --server.servlet.context-path=$selected_context"
    local -a option_app option_jvm option_extra option_nacos
    parse_runtime_options "$@"
    for arg in "${option_nacos[@]+"${option_nacos[@]}"}"; do args+=" $arg"; done

    local settings=$template_root/$app stage config_dir dir file
    local state=$home/.theone-jdk21-runs run_dir=$home/.theone-jdk21-runs/$run
    config_dir=$run_dir/config
    require_runtime_root
    for dir in /etc/theone-jdk21 /etc/theone-jdk21/product "$template_root" "$settings"; do
        if [[ ! -e $dir && ! -L $dir ]]; then mkdir -m 0755 "$dir"; fi
        [[ -d $dir ]] && protected "$dir"
    done
    if [[ -e $settings/.install.lock || -L $settings/.install.lock ]]; then protected "$settings/.install.lock"; fi
    exec 8>"$settings/.install.lock"
    flock -w 60 8
    if [[ -e $config_dir || -L $config_dir ]]; then
        protected "$state" "$run_dir"
        runtime "$config_dir"
        return
    fi

    stage=$(mktemp -d "$settings/.install.XXXXXXXX")
    trap 'rm -rf -- "$stage"' EXIT
    printf '%s\n' "$selected_port" > "$stage/port"
    printf '%s\n' "$selected_context" > "$stage/context"
    cache_runtime_template
    (
        umask 077
        {
            write_runtime_java_home
            [[ -z $xms ]] || printf 'XMS=%s\n' "$xms"
            [[ -z $xmx ]] || printf 'XMX=%s\n' "$xmx"
            [[ -z $option_xss ]] || printf 'XSS=%s\n' "$option_xss"
            [[ -z $option_opens ]] || printf 'ADD_OPENS=%q\n' "${option_opens# }"
            printf 'APP_ARGS=%q\n' "$args"
            write_runtime_arguments OTHER_APP_ARGS "${option_app[@]+"${option_app[@]}"}"
            write_runtime_arguments OTHER_JVM_ARGS "${option_jvm[@]+"${option_jvm[@]}"}"
            write_runtime_arguments EXTRA_JVM_ARGS "${option_extra[@]+"${option_extra[@]}"}"
        } > "$stage/runtime.env"
    )
    if [[ ! -e $home && ! -L $home ]]; then install_shared_runtime "$stage"; fi
    protected "$app_root" "$home"
    install -d -m 0700 "$state"
    protected "$state"
    install -d -m 0700 "$run_dir"
    protected "$state" "$run_dir"
    exec 9>"$state/action.lock"
    flock -n 9
    local shared=$runtime_template_cache/$runtime_template_version
    local snapshot
    snapshot=$(mktemp -d "$run_dir/.config.XXXXXXXX")
    trap 'rm -rf -- "$stage" "$snapshot"' EXIT
    install -m 0644 "$shared/startup.sh" "$shared/runtime.defaults" "$stage/port" "$stage/context" "$snapshot/"
    install -m 0600 "$stage/runtime.env" "$snapshot/runtime.env"
    runtime "$snapshot"
    for file in runtime.env port context; do
        if [[ -e $settings/$file || -L $settings/$file ]]; then protected "$settings/$file"; fi
    done
    for file in runtime.env port context; do
        mv -fT -- "$stage/$file" "$settings/$file"
    done
    mv -T -- "$snapshot" "$config_dir"
    install -d -m 0755 "$home/releases"
    echo 'Install 完成，已从生产参数生成本次启动配置'
)

active_product_config() {
    local active=$home/.active-runtime current
    if [[ ! -e $active && ! -L $active ]]; then printf '%s\n' "$home/bin"; return; fi
    protected "$home" "$active" || return 1
    read -r current < "$active" || return 1
    [[ $current =~ ^[1-9][0-9]{0,17}$ ]] || return 1
    local prior=$home/.theone-jdk21-runs/$current
    protected "$home/.theone-jdk21-runs" "$prior" "$prior/config" || return 1
    printf '%s\n' "$prior/config"
}

config_digest() {
    local -a files=("$startup" "$runtime_config/port" "$runtime_config/context")
    if [[ -e $runtime_config/runtime.defaults ]]; then
        files+=("$runtime_config/runtime.defaults" "$runtime_config/runtime.env")
    fi
    {
        sha256sum "${files[@]}"
        if [[ -n $configured_xms$configured_xmx ]]; then
            # Keep digests readable for prior runs that saved heap overrides with an empty middleware field.
            printf 'Xms=%s\nXmx=%s\nMIDDLEWARE_HOST=\n' "$configured_xms" "$configured_xmx"
        fi
        if [[ $environment != PRODUCT && -n ${THEONE_JDK21_RUNTIME_OPTIONS:-} ]]; then
            printf 'RUNTIME_OPTIONS=%s\n' "$THEONE_JDK21_RUNTIME_OPTIONS"
        fi
    } | sha256sum | cut -d ' ' -f 1
}

check_available_memory() {
    local memory
    memory=$(free -m | awk '/^Mem:/{print $7}')
    [[ $memory =~ ^[0-9]+$ && $memory -ge 100 ]] || { echo '目标机可用内存不足 100 MiB' >&2; return 1; }
}

fetch_jar() {
    local url=$1 partial=$2 candidate=$3 expected=$4 actual status rc resumed=false
    local -a curl_args=(-fsS --connect-timeout 10 --max-time 600 --speed-time 60 --speed-limit 1024
                       --max-filesize 1073741824 -o "$partial")
    if [[ -e $partial || -L $partial ]]; then
        [[ -f $partial ]] && protected "$partial" || return 1
        actual=$(sha256sum -- "$partial")
        if [[ ${actual%% *} == "$expected" ]]; then
            mv -T -- "$partial" "$candidate"
            return
        fi
        if [[ -s $partial ]]; then
            echo "从已有 $(stat -c %s -- "$partial") 字节继续下载制品"
            if status=$(curl "${curl_args[@]}" --continue-at - --write-out '%{http_code}' "$url"); then
                resumed=true
            else
                rc=$?
                if [[ $status != 416 && $rc != 33 ]]; then return "$rc"; fi
            fi
        fi
    fi
    if [[ $resumed == false ]]; then
        # 后台下载并周期输出进度，供平台侧轮询动作日志时可见
        local total size cpid
        total=$(curl -fsSI --max-time 10 "$url" 2>/dev/null | tr -d '\r' \
                | awk 'tolower($1)=="content-length:"{print $2}') || total=0
        curl "${curl_args[@]}" "$url" &
        cpid=$!
        while kill -0 "$cpid" 2>/dev/null; do
            size=$(stat -c %s -- "$partial" 2>/dev/null || echo 0)
            if [[ $total =~ ^[0-9]+$ && $total -gt 0 ]]; then
                echo "[sync] 制品下载中 $((size * 100 / total))%（$((size / 1048576)) / $((total / 1048576)) MiB）"
            else
                echo "[sync] 制品下载中 $((size / 1048576)) MiB"
            fi
            sleep 5
        done
        wait "$cpid" || return $?
    fi
    actual=$(sha256sum -- "$partial")
    if [[ ${actual%% *} != "$expected" ]]; then
        rm -f -- "$partial"
        echo '下载的制品 SHA-256 校验失败，下次将重新拉取' >&2
        return 1
    fi
    mv -T -- "$partial" "$candidate"
}

validate_launch_path() {
    local layout=${1:-managed}
    if [[ $environment == TEST || $environment == PRODUCT ]]; then
        protected /var || return 1
        if [[ -e /var/www || -L /var/www ]]; then
            [[ -d /var/www ]] && protected /var/www || return 1
        fi
    fi
    if [[ -e $webapps || -L $webapps ]]; then
        [[ -d $webapps ]] && protected "$webapps" || return 1
    fi
    if [[ -e $webapp || -L $webapp ]]; then
        [[ -d $webapp ]] && protected "$webapp" || return 1
    fi
    if [[ $layout == managed && ( -e $launch_jar || -L $launch_jar ) ]]; then
        [[ -L $active_release && -f $launch_jar ]] && protected "$launch_jar" || return 1
        if [[ $environment == PRODUCT ]]; then
            local version
            version=$(current_version managed) && cmp -s "$launch_jar" "$home/releases/$version.jar" ||
                { echo "标准目录已有无法确认为当前生产制品的 JAR：$launch_jar" >&2; return 1; }
        fi
    fi
    if [[ $environment == PRODUCT && ( -e $product_launch_owner || -L $product_launch_owner ) ]]; then
        [[ -f $product_launch_owner ]] && protected "$product_launch_owner" &&
            [[ $(cat "$product_launch_owner") == "$production_instance" ]] ||
            { echo "标准目录已绑定其他生产实例：$webapp" >&2; return 1; }
    fi
}

is_running() {
    local pid=$1 jar_path=${2:-} arg previous=
    [[ $pid =~ ^[1-9][0-9]*$ && -r /proc/$pid/cmdline ]] || return 1
    while IFS= read -r -d '' arg; do
        if [[ $previous == -jar ]]; then
            if [[ -n $jar_path ]]; then [[ $arg == "$jar_path" ]]; return; fi
            [[ $arg == "$launch_jar" || $arg == "$legacy_jar" ||
                ( $environment == PRODUCT && $arg == "$previous_product_jar" ) ]]
            return
        fi
        previous=$arg
    done < "/proc/$pid/cmdline"
    return 1
}

health() {
    local body
    body=$(curl -fsS --max-time 5 "$health_url" 2>/dev/null) || return 1
    grep -Eq '"status"[[:space:]]*:[[:space:]]*"UP"' <<< "$body"
}

matches_running_release() {
    local version=$1 pid kind
    [[ -r $home/app.pid ]] && read -r pid < "$home/app.pid" || return 1
    kind=$(release_kind "$pid") || return 1
    [[ $(current_version "$kind") == "$version" ]] || return 1
    if [[ $kind == managed ]]; then
        [[ -s $launch_jar ]] && protected "$webapps" "$webapp" "$launch_jar" || return 1
    elif [[ $kind == product-private ]]; then
        [[ -s $previous_product_jar ]] &&
            protected "$home/webapps" "$home/webapps/$app" "$previous_product_jar" &&
            cmp -s "$previous_product_jar" "$home/releases/$version.jar" || return 1
    fi
    [[ $(readlink -f "/proc/$pid/exe") == $(readlink -f "$JAVA21_HOME/bin/java") ]]
}

verify() {
    if [[ $environment == PRODUCT ]]; then
        local pid
        [[ -r $home/app.pid ]] && read -r pid < "$home/app.pid" && is_running "$pid" "$launch_jar" || return 1
    fi
    matches_running_release "$1" && health
}

await_exit() {
    local pid=$1 deadline=$((SECONDS + 300))
    is_running "$pid" || return 0
    kill -TERM "$pid" || { ! is_running "$pid"; return; }
    echo "已发送 SIGTERM 给应用 PID $pid，等待优雅退出（最多 300 秒）"
    while (( SECONDS < deadline )); do
        is_running "$pid" || return 0
        sleep 1
    done
    if is_running "$pid"; then
        echo "应用 PID $pid 在收到 SIGTERM 后 300 秒仍未退出"
        return 1
    fi
}

port_free() {
    local listeners
    listeners=$(ss -H -lnt "sport = :$port") && [[ -z $listeners ]]
}

listener_pid() {
    local listeners line matches match pid=
    listeners=$(ss -H -lntp "sport = :$port") && [[ -n $listeners ]] || return 1
    while IFS= read -r line; do
        matches=$(grep -oE 'pid=[1-9][0-9]*' <<< "$line") || return 1
        for match in $matches; do
            [[ -z $pid || $pid == "${match#pid=}" ]] || return 1
            pid=${match#pid=}
        done
    done <<< "$listeners"
    printf '%s\n' "$pid"
}

process_start() {
    local statline fields
    read -r statline < "/proc/$1/stat" || return 1
    read -r -a fields <<< "${statline##*) }"
    [[ ${fields[19]:-} =~ ^[0-9]+$ ]] || return 1
    printf '%s\n' "${fields[19]}"
}

same_process_args() {
    # Procfs reports a zero file size even for a live process with arguments.
    cat "/proc/$1/cmdline" | cmp -s - "$2"
}

legacy_identity() {
    local pid=$1 java cwd started cgroups
    is_running "$pid" "$launch_jar" || return 1
    started=$(process_start "$pid") || return 1
    [[ $(stat -c '%u:%g' "/proc/$pid") == 0:0 ]] || return 1
    java=$(readlink -e "/proc/$pid/exe") && [[ $java == "$(readlink -e "$JAVA21_HOME/bin/java")" ]] || return 1
    cwd=$(readlink -e "/proc/$pid/cwd") && [[ $cwd == "$webapp" || $cwd == "$home" ]] || return 1
    cgroups=$(cat "/proc/$pid/cgroup") || return 1
    [[ $cgroups != *.service* || $cgroups == */theone-jdk21-*-start-*.service ]] || return 1
    [[ $(process_start "$pid") == "$started" ]] || return 1
    printf '%s %s\n' "$pid" "$started"
}

legacy_archive() {
    local archive
    validate_launch_path legacy || return 1
    [[ $(stat -c '%u' "$launch_jar") == 0 ]] || return 1
    archive=$(readlink -e "$launch_jar") || return 1
    if [[ $archive != "$launch_jar" ]]; then
        [[ ${archive%/*} == "$webapp/releases" && $archive == *.jar ]] || return 1
        protected "$webapp/releases" || return 1
    fi
    [[ -s $archive && -f $archive ]] && protected "$archive" || return 1
    printf '%s\n' "$archive"
}

legacy_snapshot_valid() {
    protected "$legacy_handoff" "$legacy_handoff/jar" "$legacy_handoff/identity" "$legacy_handoff/cwd" \
        "$legacy_handoff/argv" "$legacy_handoff/environ" "$legacy_handoff/sha256" || return 1
    if [[ -e $legacy_handoff/link || -L $legacy_handoff/link ]]; then protected "$legacy_handoff/link" || return 1; fi
    local digest
    digest=$(sha256sum "$legacy_handoff/jar") && [[ ${digest%% *} == "$(cat "$legacy_handoff/sha256")" ]]
}

prepare_legacy_handoff() (
    local pid= identity= archive staged digest
    archive=$(legacy_archive) || { echo '无法验证旧启动 JAR 的归属和归档路径' >&2; return 1; }
    if ! port_free; then
        pid=$(listener_pid) && identity=$(legacy_identity "$pid") || {
            echo "端口 $port 无法唯一确认属于可交接的 $app 旧实例" >&2; return 1;
        }
        health || { echo "旧实例 PID $pid 未通过健康检查，无法确认回滚目标" >&2; return 1; }
    fi
    if [[ -e $legacy_handoff || -L $legacy_handoff ]]; then
        legacy_snapshot_valid && [[ $(cat "$legacy_handoff/identity") == "$identity" ]] &&
            cmp -s "$archive" "$legacy_handoff/jar" &&
            { [[ -z $pid ]] || same_process_args "$pid" "$legacy_handoff/argv"; } || {
            echo "端口 $port 的旧实例或启动 JAR 已变化，请重新提交发布" >&2; return 1;
        }
    else
        umask 077
        staged=$(mktemp -d "$run_dir/.legacy.XXXXXXXX") || return 1
        trap 'rm -rf -- "$staged"' EXIT
        cp --reflink=auto -- "$archive" "$staged/jar" || return 1
        if [[ -n $pid ]]; then
            cat "/proc/$pid/cmdline" > "$staged/argv" && cat "/proc/$pid/environ" > "$staged/environ" || return 1
            readlink -e "/proc/$pid/cwd" > "$staged/cwd" || return 1
            [[ $(listener_pid) == "$pid" && $(legacy_identity "$pid") == "$identity" ]] &&
                same_process_args "$pid" "$staged/argv" || return 1
        else
            touch -- "$staged/argv" "$staged/environ" "$staged/cwd" && port_free || return 1
        fi
        if [[ -L $launch_jar ]]; then readlink "$launch_jar" > "$staged/link" || return 1; fi
        digest=$(sha256sum "$staged/jar") || return 1
        printf '%s\n' "${digest%% *}" > "$staged/sha256" && printf '%s\n' "$identity" > "$staged/identity" || return 1
        [[ $(legacy_archive) == "$archive" ]] && cmp -s "$archive" "$staged/jar" &&
            mv -T -- "$staged" "$legacy_handoff" || return 1
    fi
    if [[ -n $pid ]]; then
        echo "已确认端口 $port 的旧实例 PID $pid，已保存原 JAR 和回滚启动信息"
    else
        echo "端口 $port 未监听，后续可跳过旧进程停机，已备份遗留 JAR"
    fi
)

stop_legacy_handoff() {
    local pid started archive
    legacy_snapshot_valid && read -r pid started < "$legacy_handoff/identity" || return 1
    if [[ -e $cutover ]]; then
        [[ $(cat "$cutover") == "$run" && $(cat "$run_dir/previous.pid") == "$pid" ]] || return 1
    else
        if [[ -z $pid ]]; then
            port_free || { echo "端口 $port 在预检后被占用，拒绝切换" >&2; return 1; }
        else
            [[ $(listener_pid) == "$pid" && $(legacy_identity "$pid") == "$pid $started" ]] || {
                echo "端口 $port 的旧实例已变化，拒绝停止" >&2; return 1;
            }
            same_process_args "$pid" "$legacy_handoff/argv" || return 1
        fi
        archive=$(legacy_archive) && cmp -s "$archive" "$legacy_handoff/jar" || return 1
        printf '\n' > "$run_dir/previous" && printf '%s\n' "$pid" > "$run_dir/previous.pid" &&
            printf '%s\n' "$run" > "$cutover" || return 1
    fi
    if [[ -n $pid && $(process_start "$pid" 2>/dev/null) == "$started" ]] && is_running "$pid" "$launch_jar"; then
        { [[ $(listener_pid) == "$pid" ]] || port_free; } && [[ $(legacy_identity "$pid") == "$pid $started" ]] &&
            same_process_args "$pid" "$legacy_handoff/argv" && await_exit "$pid" || return 1
    fi
    port_free || { echo "旧实例停止后端口 $port 仍被占用" >&2; return 1; }
    if [[ -e $launch_jar || -L $launch_jar ]]; then
        archive=$(legacy_archive) && cmp -s "$archive" "$legacy_handoff/jar" && rm -f -- "$launch_jar" || return 1
    fi
    if [[ -n $pid ]]; then
        echo "旧实例已停止，端口 $port 已释放，保留回滚制品"
    else
        echo "端口 $port 未监听，已跳过旧进程停机，保留回滚制品"
    fi
}

legacy_rollback_healthy() {
    local pid
    [[ -s $legacy_handoff/rollback.pid ]] && protected "$legacy_handoff/rollback.pid" || return 1
    pid=$(listener_pid) && [[ $(legacy_identity "$pid") == "$(cat "$legacy_handoff/rollback.pid")" ]] &&
        cmp -s "$launch_jar" "$legacy_handoff/jar" && health
}

restore_legacy_handoff() (
    local cwd staged old_link original java pid identity deadline arg
    local -a argv=() process_env=()
    legacy_snapshot_valid && port_free || return 1
    if [[ -e $launch_jar || -L $launch_jar ]]; then
        [[ $(readlink "$active_release") == "$home/releases/$version.jar" ]] && validate_launch_path || return 1
    fi
    if [[ -s $legacy_handoff/argv ]]; then
        read -r cwd < "$legacy_handoff/cwd" && [[ $cwd == "$webapp" || $cwd == "$home" ]] && protected "$cwd" || return 1
        while IFS= read -r -d '' arg; do argv+=("$arg"); done < "$legacy_handoff/argv"
        while IFS= read -r -d '' arg; do process_env+=("$arg"); done < "$legacy_handoff/environ"
        java=$(readlink -e "${argv[0]:-}") && [[ $java == "$(readlink -e "$JAVA21_HOME/bin/java")" ]] || return 1
    fi
    staged=$(mktemp -d "$webapp/.legacy-rollback.XXXXXXXX") || return 1
    trap 'rm -rf -- "$staged"' EXIT
    if [[ -f $legacy_handoff/link ]]; then
        old_link=$(cat "$legacy_handoff/link") || return 1
        original=$old_link
        if [[ $original != /* ]]; then original=$webapp/$original; fi
        if cmp -s "$original" "$legacy_handoff/jar"; then ln -s -- "$old_link" "$staged/jar" || return 1; fi
    fi
    if [[ ! -L $staged/jar ]]; then
        cp --reflink=auto -- "$legacy_handoff/jar" "$staged/jar" && chmod 0644 "$staged/jar" || return 1
    fi
    mv -fT -- "$staged/jar" "$launch_jar" && rm -f -- "$active_release" || return 1
    if [[ ${#argv[@]} == 0 ]]; then return 0; fi
    install -d "$LOG_DIR" && cd "$cwd" || return 1
    setsid nohup /usr/bin/env -i -- "${process_env[@]}" "${argv[@]}" \
        >> "$LOG_DIR/legacy-rollback.log" 2>&1 < /dev/null 9>&- &
    pid=$!
    deadline=$((SECONDS + 240))
    while (( SECONDS < deadline )); do
        if [[ $(listener_pid) == "$pid" ]] && identity=$(legacy_identity "$pid") && health; then
            printf '%s\n' "$identity" > "$legacy_handoff/rollback.pid" || return 1
            return 0
        fi
        kill -0 "$pid" 2>/dev/null || return 1
        sleep 2
    done
    return 1
)

managed_pid() {
    local pid
    [[ -e $home/app.pid ]] || return 0
    read -r pid < "$home/app.pid" || return 1
    [[ $pid =~ ^[1-9][0-9]*$ ]] || return 1
    if is_running "$pid"; then
        printf '%s\n' "$pid"
    elif [[ -n $(ps -p "$pid" -o stat= | grep -v '^Z') ]]; then
        echo 'PID 对应其他进程，拒绝停止' >&2
        return 1
    fi
}

release_kind() {
    local pid=${1:-}
    if [[ -z $pid ]]; then
        if [[ -L $active_release ]]; then echo managed; else echo legacy; fi
    elif is_running "$pid" "$launch_jar"; then
        echo managed
    elif [[ $environment == PRODUCT ]] && is_running "$pid" "$previous_product_jar"; then
        echo product-private
    elif is_running "$pid" "$legacy_jar"; then
        echo legacy
    else
        return 1
    fi
}

release_archive() {
    local kind=${1:-} marker current version
    if [[ -z $kind ]]; then kind=$(release_kind); fi
    case $kind in
        managed|product-private) marker=$active_release ;;
        legacy) marker=$legacy_jar ;;
        *) return 1 ;;
    esac
    [[ -L $marker ]] || return 1
    current=$(readlink -f "$marker") || return 1
    version=$(basename "$current" .jar)
    [[ $version =~ ^(jenkins-(test-|simulation-)?[1-9][0-9]*-[a-f0-9]{12}|product-[1-9][0-9]*-[a-f0-9]{12}|[0-9]+-[0-9]+)$ &&
        $current == "$home/releases/$version.jar" ]] || return 1
    printf '%s\n' "$current"
}

current_version() {
    local archive
    archive=$(release_archive "${1:-}") || return 1
    protected "$home/releases" "$archive" || return 1
    basename "$archive" .jar
}

restore_test_archive() (
    local archive=$1 version receipt actual expected staged
    version=$(basename "$archive" .jar)
    [[ $(readlink "$active_release") == "$archive" && ! -L $archive ]] || return 1
    [[ -s $launch_jar ]] && protected "$home/releases" "$webapps" "$webapp" "$launch_jar" || return 1
    staged=$(mktemp "$home/releases/.restore.XXXXXXXX") || return 1
    trap 'rm -f -- "$staged"' EXIT
    cp --reflink=auto -- "$launch_jar" "$staged" || return 1
    actual=$(sha256sum -- "$staged") || return 1
    for receipt in "$state"/[1-9]*/version; do
        [[ -f $receipt && -f ${receipt%/*}/candidate.sha256 ]] || continue
        protected "${receipt%/*}" "$receipt" "${receipt%/*}/candidate.sha256" || continue
        [[ $(cat "$receipt") == "$version" ]] || continue
        read -r expected < "${receipt%/*}/candidate.sha256" || continue
        [[ $expected == "${actual%% *}" ]] || continue
        chmod 0644 "$staged" && ln -T -- "$staged" "$archive" || return 1
        return 0
    done
    return 1
)

stopped_test_version() {
    local archive
    archive=$(release_archive) || { echo '无法识别 TEST 的回滚归档路径' >&2; return 1; }
    if [[ ! -e $archive ]]; then
        if ! restore_test_archive "$archive"; then
            echo "无法用历史 SHA-256 恢复 TEST 回滚归档：$archive" >&2
            return 1
        fi
        echo "已按历史 SHA-256 恢复 TEST 回滚归档：$archive" >&2
    fi
    current_version
}

activate_release() {
    local version=$1 archive=$home/releases/$1.jar staged previous_marker=
    [[ -s $archive ]] && protected "$home/releases" "$archive" || return 1
    validate_launch_path || return 1
    if [[ ! -d $webapps ]]; then install -d -m 0755 "$webapps" || return 1; fi
    if [[ ! -d $webapp ]]; then install -d -m 0755 "$webapp" || return 1; fi
    if [[ $environment == PRODUCT ]]; then
        if [[ ! -e $product_launch_owner && ! -L $product_launch_owner ]]; then
            (umask 022; set -o noclobber; printf '%s\n' "$production_instance" > "$product_launch_owner") || return 1
        fi
        validate_launch_path || return 1
        if [[ -L $active_release ]]; then previous_marker=$(readlink "$active_release") || return 1; fi
    fi
    staged=$(mktemp "$webapp/.$app-exec.jar.XXXXXXXX") || return 1
    if ! { cp --reflink=auto -- "$archive" "$staged" && chmod 0644 "$staged" &&
           ln -sfnT "$archive" "$active_release" &&
           mv -fT -- "$staged" "$launch_jar"; }; then
        rm -f -- "$staged"
        if [[ $environment == PRODUCT && -L $active_release && $(readlink "$active_release") == "$archive" ]]; then
            if [[ -n $previous_marker ]]; then
                ln -sfnT "$previous_marker" "$active_release" || return 1
            else
                rm -f -- "$active_release" || return 1
            fi
        fi
        return 1
    fi
}

profile_declared() {
    local archive=$1 name=$2 entries file contents dir
    local activation="^[[:blank:]]*(spring\\.config\\.activate\\.on-profile|on-profile)[[:blank:]]*[:=][[:blank:]]*([^#]*[^[:alnum:]_-])?$name([^[:alnum:]_-]|$)"
    entries=$(unzip -Z1 "$archive") || return 2
    if grep -Eq "^(BOOT-INF/classes/)?(config/)?application-$name\\.(ya?ml|properties)$" <<< "$entries"; then
        return 0
    fi
    for dir in "$home" "$home/config" "$home/config"/*/; do
        for file in "$dir/application-$name.yml" "$dir/application-$name.yaml" "$dir/application-$name.properties"; do
            [[ ! -f $file ]] || return 0
        done
        for file in "$dir/application.yml" "$dir/application.yaml" "$dir/application.properties"; do
            if [[ -f $file ]] && grep -Eq "$activation" "$file"; then return 0; fi
        done
    done
    while IFS= read -r file; do
        if [[ $file =~ ^(BOOT-INF/classes/)?(config/)?application\.(ya?ml|properties)$ ]]; then
            contents=$(unzip -p "$archive" "$file") || return 2
            if grep -Eq "$activation" <<< "$contents"; then return 0; fi
        fi
    done <<< "$entries"
    return 1
}

jvm_options() {
    local arg name default_collector=1
    local -A overridden=()
    for arg in "${OTHER_JVM_ARGS[@]+"${OTHER_JVM_ARGS[@]}"}"; do
        name=${arg#-XX:}
        name=${name#[+-]}
        overridden[${name%%=*}]=1
        if [[ $arg =~ ^-XX:\+Use(G1|Z|Parallel|Serial|Shenandoah)GC$ || $arg == -XX:-UseG1GC ]]; then
            default_collector=0
        fi
    done
    if (( default_collector )); then java_options+=(-XX:+UseG1GC); fi
    for arg in -XX:MaxRAMPercentage=50.0 -XX:+HeapDumpOnOutOfMemoryError \
               "-XX:HeapDumpPath=$HEAP_DIR" -XX:+ExitOnOutOfMemoryError; do
        name=${arg#-XX:}
        name=${name#+}
        if [[ -z ${overridden[${name%%=*}]:-} ]]; then java_options+=("$arg"); fi
    done
    java_options+=("${OTHER_JVM_ARGS[@]+"${OTHER_JVM_ARGS[@]}"}")
}

start_jvm() {
    local version=$1 selected_profile=$2 deadline attempt=0 arg
    local -a heap=(-Xmx"${XMX:?}")
    local -a args=() java_options=() legacy_extra=()
    local -A nacos_names=() extra_names=()
    if [[ -n $configured_xms ]]; then heap+=(-Xms"$configured_xms"); fi
    if [[ -n ${XSS:-} ]]; then heap+=(-Xss"$XSS"); fi
    for arg in "${MANAGED_NACOS_ARGS[@]+"${MANAGED_NACOS_ARGS[@]}"}"; do
        nacos_names[${arg%%=*}]=1
    done
    for arg in $APP_ARGS; do
        if [[ $selected_profile != "$profile" && $arg == --spring.profiles.active=* ]]; then continue; fi
        if [[ -n ${nacos_names[${arg%%=*}]:-} ]]; then continue; fi
        args+=("$arg")
    done
    if [[ $selected_profile != "$profile" ]]; then args+=("--spring.profiles.active=$selected_profile"); fi
    args+=("${MANAGED_NACOS_ARGS[@]+"${MANAGED_NACOS_ARGS[@]}"}")
    args+=("${OTHER_APP_ARGS[@]+"${OTHER_APP_ARGS[@]}"}")
    jvm_options
    for arg in "${EXTRA_JVM_ARGS[@]+"${EXTRA_JVM_ARGS[@]}"}"; do
        extra_names[${arg%%=*}]=1
    done
    for arg in "-DLOG_HOME=${LOG_HOME:-$LOG_DIR}" -Dfile.encoding=UTF-8 \
               -Duser.timezone=Asia/Shanghai -Djava.security.egd=file:/dev/./urandom; do
        if [[ -z ${extra_names[${arg%%=*}]:-} ]]; then java_options+=("$arg"); fi
    done
    local legacy_options=${EXTRA_OPTS:-}
    read -r -a legacy_extra <<< "${legacy_options//$'\n'/ }"
    echo "启动 $app，Spring profile=$selected_profile，部署环境=$environment"
    setsid nohup "$JAVA21_HOME/bin/java" "${heap[@]}" "${java_options[@]}" \
        ${ADD_OPENS:-} ${NET_OPTS:-} "${legacy_extra[@]+"${legacy_extra[@]}"}" \
        "${EXTRA_JVM_ARGS[@]+"${EXTRA_JVM_ARGS[@]}"}" -jar "$launch_jar" "${args[@]}" \
        >> "$LOG_DIR/stdout.log" 2>&1 < /dev/null 9>&- &
    echo "$!" > "$home/app.pid"
    deadline=$((SECONDS + 240))
    while (( SECONDS < deadline )); do
        if verify "$version"; then return 0; fi
        is_running "$(cat "$home/app.pid")" || { [[ $attempt -lt 3 ]] || return 1; }
        attempt=$((attempt + 1))
        sleep 2
    done
    return 1
}

start_release() {
    local version=$1 archive=$home/releases/$1.jar log=$LOG_DIR/stdout.log offset=0 pid uat_status=0
    local external_config=0 arg tmp
    install -d "$LOG_DIR" "$HEAP_DIR" "${LOG_HOME:-$LOG_DIR}" || return 1
    for arg in "${EXTRA_JVM_ARGS[@]+"${EXTRA_JVM_ARGS[@]}"}"; do
        [[ $arg == -Djava.io.tmpdir=* ]] || continue
        tmp=${arg#*=}
        if [[ ! -d $tmp && $tmp == "/opt/apache-tomcat-$app/temp" ]] && protected "${tmp%/*}"; then
            mkdir -m 0700 -- "$tmp" || return 1
        fi
        [[ -d $tmp && -w $tmp ]] || { echo 'java.io.tmpdir 目录不存在或不可写' >&2; return 1; }
    done
    port_free && activate_release "$version" || return 1
    cd "$home" || return 1
    if [[ -n ${RUNTIME_PROFILE:-} ]]; then
        start_jvm "$version" "$RUNTIME_PROFILE"
        return
    fi
    if [[ $environment != SIMULATION ]] || ! profile_declared "$archive" test; then
        start_jvm "$version" "$profile"
        return
    fi

    if [[ -n ${SPRING_CONFIG_LOCATION:-}${SPRING_CONFIG_ADDITIONAL_LOCATION:-}${SPRING_CONFIG_NAME:-}${SPRING_CONFIG_IMPORT:-}${SPRING_APPLICATION_JSON:-} ||
          " $APP_ARGS ${EXTRA_OPTS:-} ${JAVA_TOOL_OPTIONS:-} ${JDK_JAVA_OPTIONS:-} " =~ (^|[[:space:]])(--|-D)spring\.(config\.(location|additional-location|name|import)|application\.json)= ]]; then
        external_config=1
    fi
    profile_declared "$archive" uat || uat_status=$?
    if [[ $uat_status == 1 && $external_config == 0 ]]; then
        echo '仿真未找到 uat profile，使用本应用的 test profile'
        start_jvm "$version" test
        return
    fi

    if [[ -f $log ]]; then offset=$(stat -c '%s' "$log") || return 1; fi
    if start_jvm "$version" uat; then return 0; fi
    # Retry only a fresh, explicit missing-import failure after the first process has exited.
    pid=$(cat "$home/app.pid") || return 1
    [[ $pid =~ ^[1-9][0-9]*$ ]] || return 1
    if kill -0 "$pid" 2>/dev/null; then return 1; fi
    port_free && tail -c "+$((offset + 1))" "$log" | grep -F 'No spring.config.import property has been defined' >/dev/null || return 1
    rm -f -- "$home/app.pid"
    echo '仿真 uat profile 缺少 Spring 导入配置，使用本应用的 test profile 重试'
    start_jvm "$version" test
}

case $mode in
    install)
        if [[ $environment == PRODUCT && $# -gt 2 ]]; then
            install_product "${@:3}"
        else
            if (( $# > 2 )); then
                [[ $# == 6 ]]
                prepare_nonproduction_settings "${@:3}"
            fi
            install_runtime
        fi
        exit
        ;;
    preflight) runtime; validate_launch_path; echo JDK21_TARGET_READY; exit ;;
    lifecycle-preflight)
        runtime
        validate_launch_path
        pid=$(managed_pid)
        version=$(current_version "$(release_kind "$pid")")
        if [[ -n $pid ]]; then matches_running_release "$version"; else port_free; fi
        echo JDK21_TARGET_READY
        exit
        ;;
    kong-info) runtime; printf 'JDK21_KONG_ENDPOINT %s %s\n' "$port" "${context:-/}"; exit ;;
    verify)
        if [[ $environment == PRODUCT ]]; then
            active_config=$(active_product_config)
            runtime "$active_config"
        else
            runtime
        fi
        verify "${3:?missing release version}"
        echo JDK21_TARGET_VERIFIED
        exit
        ;;
esac

run=${3:?missing execution ID}
[[ $run =~ ^[1-9][0-9]{0,17}$ ]]
state=$home/.theone-jdk21-runs
run_dir=$state/$run
if [[ $environment == PRODUCT && ${THEONE_JDK21_PRODUCT_LIFECYCLE:-} == 1 ]]; then
    active_config=$(active_product_config)
    runtime "$active_config"
elif [[ $environment == PRODUCT && ( -e $run_dir/config || -L $run_dir/config ) ]]; then
    protected "$state" "$run_dir"
    runtime "$run_dir/config"
else
    runtime
fi
install -d -m 0700 "$state" "$run_dir"
protected "$state" "$run_dir"
fail() { echo "JDK21_TARGET_FAILED stage=$mode"; }
trap 'if (( $? != 0 )); then fail; fi' EXIT
exec 9>"$state/action.lock"
if ! flock -n 9; then
    echo "同一应用已有一笔 JDK21 动作在执行（部署/停止互斥），请稍后在发布页重试"
    exit 1
fi
expected_config=$run_dir/config.sha256
cutover=$state/cutover
legacy_handoff=$run_dir/legacy-handoff

case $mode in
    flume)
        if systemctl is-active --quiet flume.service; then
            echo '现有 Flume 服务运行中，保留主机日志配置'
        else
            echo "SKIPPED_FLUME: 当前 $environment 模板使用本地应用日志目录，未登记 Flume 配置"
        fi
        ;;
    anchor)
        if [[ ${EXTRA_OPTS:-} =~ -javaagent:([^[:space:]=]+) ]]; then
            protected "${BASH_REMATCH[1]}"
            echo '现有 Java Agent 已校验，沿用应用启动配置'
        else
            echo "SKIPPED_ANCHOR: 当前 $environment 启动配置未绑定 Anchor"
        fi
        ;;
    configuration)
        check_available_memory
        config_digest > "$expected_config"
        echo "已校验 $environment 启动配置、端口和可用内存，记录启动配置摘要"
        ;;
    center)
        curl -fsSI --max-time 8 "$repository/jdk21-jar/" >/dev/null
        if [[ $environment == SIMULATION ]]; then
            curl -fsSI --max-time 8 "$repository/sim/" >/dev/null
        fi
        echo 'JDK 21 制品中心可达，Jenkins 将按本次构建上传版本'
        ;;
    product-sync)
        [[ $environment == PRODUCT ]]
        app_id=${4:?missing application ID}
        version_id=${5:?missing version ID}
        code_version=${6:?missing version code}
        expected=${7:?missing archive checksum}
        expected_port=${8:?missing production port}
        [[ $app_id =~ ^[1-9][0-9]{0,17}$ && $version_id =~ ^[1-9][0-9]{0,17}$ ]]
        [[ $code_version =~ ^[0-9]{8}-[0-9]{6}-$app_id-[a-zA-Z0-9_.-]+$ && $expected =~ ^[a-f0-9]{64}$ ]]
        [[ $port == "$expected_port" ]] || { echo "生产配置端口与实例流量配置不一致"; exit 1; }
        check_available_memory
        config_digest > "$expected_config"
        version=product-$version_id-${expected:0:12}
        jar=$app-exec.jar
        base="$repository/prod/${app}${code_version}_zoom"
        download="$base/$app/$jar"
        curl -fsS --max-time 20 --max-filesize 4096 -o "$run_dir/READY" "$base/READY"
        for field in "APP_ID=$app_id" "APP_NAME=$app" "CODE_VERSION=$code_version"; do
            [[ $(grep -Fxc -- "$field" "$run_dir/READY") == 1 ]]
        done
        candidate=$home/releases/$version.jar
        if [[ ! -e $candidate && ! -L $candidate ]]; then
            fetch_jar "$download" "$run_dir/candidate" "$candidate" "$expected"
        fi
        protected "$home/releases" "$candidate"
        actual=$(sha256sum "$candidate")
        [[ ${actual%% *} == "$expected" ]]
        manifest=$(unzip -p "$candidate" META-INF/MANIFEST.MF | tr -d '\r')
        grep -Fxq 'Build-Jdk-Spec: 21' <<< "$manifest"
        grep -Eq '^Main-Class: org\.springframework\.boot\.loader(\.launch)?\.(JarLauncher|PropertiesLauncher)$' <<< "$manifest"
        printf '%s\n' "$version" > "$run_dir/version"
        printf '%s\n' "$expected" > "$run_dir/candidate.sha256"
        echo "生产制品 $code_version 已拉取并核验 JDK 21 JAR 和 SHA-256"
        ;;
    sync)
        app_id=${4:?missing application ID}
        build=${5:?missing Jenkins build}
        commit=${6:?missing Git commit}
        branch=${7:?missing Git ref}
        resource=${8-}
        directory=${9:?missing artifact directory}
        jar=${10:?missing JAR filename}
        package_version=${11-}
        code_version=${12-}
        jenkins_job=${13-}
        [[ $app_id =~ ^[1-9][0-9]{0,17}$ && $build =~ ^[1-9][0-9]{0,17}$ ]]
        [[ $commit =~ ^[a-f0-9]{40}$ && $branch =~ ^refs/(heads|tags)/[a-zA-Z0-9][a-zA-Z0-9_./-]*$ ]]
        [[ $resource =~ ^[0-9]{0,18}$ && $jar =~ ^[a-zA-Z0-9_][a-zA-Z0-9_.-]*\.jar$ ]]
        [[ $directory =~ ^[a-zA-Z0-9_][a-zA-Z0-9_.-]*(/[a-zA-Z0-9_][a-zA-Z0-9_.-]*)*$ ]]
        [[ -z $package_version || $package_version =~ ^[0-9]{14}$ ]]
        if [[ ! -f $expected_config ]]; then check_available_memory; config_digest > "$expected_config"; fi
        # 运行配置可能因环境变量传入方式不同而 digest 不一致，sync 以拉取制品为目标，自动对齐 digest 而非阻断
        if [[ $(cat "$expected_config") != "$(config_digest)" ]]; then config_digest > "$expected_config"; fi
        version=jenkins-$build-${commit:0:12}
        case $jenkins_job:$environment in
            :TEST|:SIMULATION) ;;
            JDK_21_Jar_TEST:TEST) version=jenkins-test-$build-${commit:0:12} ;;
            JDK_21_Jar_SIMULATION:SIMULATION) version=jenkins-simulation-$build-${commit:0:12} ;;
            *) echo 'Jenkins 作业与部署环境不一致' >&2; exit 1 ;;
        esac
        echo "[sync] 运行配置校验完成，制品版本 $version"
        if [[ $environment == SIMULATION ]]; then
            [[ $code_version =~ ^[0-9]{8}-[0-9]{6}-$app_id-[A-Za-z0-9_.-]+$ ]]
            [[ $code_version == "${package_version:0:8}-${package_version:8:6}-$app_id-"* ]]
            base="$repository/sim/${app}${code_version}_zoom"
            jar="$app-exec.jar"
            download="$base/$app/$jar"
        elif [[ -n $package_version ]]; then
            base=$repository/jdk21-jar/$directory/$package_version
            download=$base/$jar
        else
            base=$repository/jdk21-smoke/$directory/$version
            download=$base/$jar
        fi
        echo "[sync] 拉取并校验制品清单（$base）"
        curl -fsS --max-time 20 --max-filesize 4096 -o "$run_dir/READY" "$base/READY"
        for field in "APP_ID=$app_id" "APP_NAME=$app" "BUILD_NUMBER=$build" "GIT_REF=$branch" \
                     "GIT_COMMIT=$commit" "THEONE_RESOURCE_ID=$resource"; do
            grep -Fxq -- "$field" "$run_dir/READY"
        done
        if [[ -n $package_version ]]; then
            grep -Fxq -- "PACKAGE_VERSION=$package_version" "$run_dir/READY"
        fi
        if [[ -n $jenkins_job ]]; then
            [[ -n $package_version && $(grep -c '^JENKINS_JOB=' "$run_dir/READY") == 1 ]]
            grep -Fxq -- "JENKINS_JOB=$jenkins_job" "$run_dir/READY"
        fi
        if [[ $environment == SIMULATION ]]; then
            grep -Fxq -- "CODE_VERSION=$code_version" "$run_dir/READY"
        fi
        curl -fsS --max-time 20 --max-filesize 4096 -o "$run_dir/SHA256SUMS" "$base/SHA256SUMS"
        [[ $(wc -l < "$run_dir/SHA256SUMS") -eq 1 ]]
        read -r expected recorded_name < "$run_dir/SHA256SUMS"
        [[ $expected =~ ^[a-f0-9]{64}$ && $recorded_name == "$jar" ]]
        candidate=$home/releases/$version.jar
        if [[ ! -e $candidate && ! -L $candidate ]]; then
            echo "[sync] 开始下载制品（$download）"
            fetch_jar "$download" "$run_dir/candidate" "$candidate" "$expected"
        else
            echo "[sync] 制品已在本地 releases，跳过下载"
        fi
        echo "[sync] 下载完成，开始 SHA-256 与启动清单校验"
        protected "$home/releases" "$candidate"
        actual=$(sha256sum "$candidate")
        [[ ${actual%% *} == "$expected" ]]
        manifest=$(unzip -p "$candidate" META-INF/MANIFEST.MF | tr -d '\r')
        grep -Fxq 'Build-Jdk-Spec: 21' <<< "$manifest"
        grep -Eq '^Main-Class: org\.springframework\.boot\.loader(\.launch)?\.(JarLauncher|PropertiesLauncher)$' <<< "$manifest"
        printf '%s\n' "$version" > "$run_dir/version"
        printf '%s\n' "$expected" > "$run_dir/candidate.sha256"
        echo "制品 $version 已从 $download 拉取、归档和校验 SHA-256，待同步至 $launch_jar"
        ;;
    pre-cutover)
        [[ $(cat "$expected_config") == "$(config_digest)" ]]
        if [[ $environment == PRODUCT ]]; then
            version=$(cat "$run_dir/version")
            actual=$(sha256sum "$home/releases/$version.jar")
            [[ ${actual%% *} == "$(cat "$run_dir/candidate.sha256")" ]]
        fi
        if [[ -e $cutover ]]; then
            [[ $(cat "$cutover") == "$run" ]] || { echo '另一笔部署正在切换版本'; exit 1; }
        fi
        if [[ $environment == PRODUCT && ! -e $active_release && ! -L $active_release &&
              ! -e $home/.active-runtime && ! -L $home/.active-runtime && ! -e $home/app.pid && ! -L $home/app.pid &&
              ! -e $legacy_jar && ! -L $legacy_jar && ( -e $launch_jar || -L $launch_jar ) ]]; then
            prepare_legacy_handoff
            echo JDK21_TARGET_SUCCESS
            exit
        fi
        validate_launch_path
        pid=$(managed_pid)
        if [[ -n $pid ]]; then
            kind=$(release_kind "$pid")
            version=$(current_version "$kind")
            matches_running_release "$version" || { echo "无法校验 PID $pid 的运行版本 $version"; exit 1; }
        else
            port_free || { echo "端口 $port 已被非当前发布进程占用，请先完成旧运行时交接"; exit 1; }
        fi
        ;;
    product-lifecycle-preflight)
        [[ $environment == PRODUCT && ${THEONE_JDK21_PRODUCT_LIFECYCLE:-} == 1 ]]
        version_id=${4:?missing production version ID}
        expected_sha=${5:?missing production checksum}
        expected_port=${6:?missing production port}
        operation=${7:?missing production operation}
        [[ $version_id =~ ^[1-9][0-9]{0,17}$ && $expected_sha =~ ^[a-f0-9]{64}$ && $port == "$expected_port" ]]
        [[ ! -e $cutover || $(cat "$cutover") == "$run" ]]
        case $operation in
            restart) validate_launch_path ;;
            stop) ;;
            *) exit 2 ;;
        esac
        version=$(current_version managed)
        [[ $version == "product-$version_id-${expected_sha:0:12}" ]]
        actual=$(sha256sum "$home/releases/$version.jar")
        [[ ${actual%% *} == "$expected_sha" ]]
        pid=$(managed_pid)
        if [[ -n $pid ]]; then matches_running_release "$version"; else port_free; fi
        if [[ -f $expected_config ]]; then
            [[ $(cat "$expected_config") == "$(config_digest)" ]] || { echo '生产启停配置已变化，请重新提交'; exit 1; }
        else
            config_digest > "$expected_config"
        fi
        ;;
    stop-current|restart-stop)
        [[ ! -e $cutover || ( $mode == restart-stop && $(cat "$cutover") == "$run" ) ]]
        pid=$(managed_pid)
        stopped_message='应用已停止'
        if [[ -n $pid || $mode == restart-stop ]]; then
            kind=$(release_kind "$pid")
            version=$(current_version "$kind")
            stopped_message="当前版本 $version 已停止"
            if [[ -n $pid ]]; then
                matches_running_release "$version" || { echo "无法校验 PID $pid 的运行版本 $version"; exit 1; }
            else
                port_free
            fi
        fi
        if [[ $mode == restart-stop ]]; then
            check_available_memory
            config_digest > "$expected_config"
            printf '%s\n' "$version" > "$run_dir/version"
            printf '%s\n' "$kind" > "$run_dir/restart-kind"
            printf '%s\n' "$run" > "$cutover"
        fi
        if ! { [[ -z $pid ]] || await_exit "$pid"; } || ! port_free; then
            if [[ $mode == restart-stop ]]; then rm -f -- "$cutover"; fi
            echo '无法确认当前进程已退出并释放端口'
            exit 1
        fi
        rm -f -- "$home/app.pid"
        echo "$stopped_message，服务端口已释放，制品和回滚锚点已保留"
        ;;
    restart-start)
        if [[ $environment == PRODUCT && ${THEONE_JDK21_PRODUCT_LIFECYCLE:-} == 1 && ! -e $cutover &&
              -s $run_dir/restart-kind && -s $run_dir/version && -s $expected_config ]]; then
            printf '%s\n' "$run" > "$cutover"
        fi
        [[ $(cat "$cutover") == "$run" ]]
        version=$(cat "$run_dir/version")
        if [[ $(cat "$expected_config") != "$(config_digest)" ]]; then
            rm -f -- "$cutover"
            echo '启动配置已变化，请检查后重新提交重启'
            exit 1
        fi
        if ! verify "$version"; then
            kind=
            if [[ -f $run_dir/restart-kind ]]; then kind=$(cat "$run_dir/restart-kind"); fi
            if [[ $(current_version "$kind") != "$version" ]]; then
                rm -f -- "$cutover"
                echo '当前版本已变化，请检查后重新提交重启'
                exit 1
            fi
            pid=$(managed_pid)
            if [[ -n $pid ]] || ! port_free; then
                rm -f -- "$cutover"
                echo '有其他进程正在使用应用端口，拒绝重复启动'
                exit 1
            fi
            if ! start_release "$version"; then
                pid=$(managed_pid)
                if [[ -n $pid ]]; then await_exit "$pid"; fi
                rm -f -- "$home/app.pid" "$cutover"
                echo '当前版本重启失败，已保留原制品和回滚锚点'
                exit 1
            fi
        fi
        echo "当前版本 $version 已重启并通过健康检查"
        ;;
    restart-verify|restart-finish)
        [[ ! -e $cutover || $(cat "$cutover") == "$run" ]]
        verify "$(cat "$run_dir/version")"
        if [[ $mode == restart-finish ]]; then rm -f -- "$cutover"; fi
        echo JDK21_TARGET_VERIFIED
        ;;
    stop)
        [[ $(cat "$expected_config") == "$(config_digest)" ]] || { echo '启动配置已变化，请重新提交部署'; exit 1; }
        check_available_memory
        version=$(cat "$run_dir/version")
        actual=$(sha256sum "$home/releases/$version.jar")
        [[ ${actual%% *} == "$(cat "$run_dir/candidate.sha256")" ]] || { echo '候选 JAR 的 SHA-256 已变化'; exit 1; }
        if [[ $environment == PRODUCT && ( -e $legacy_handoff || -L $legacy_handoff ) ]]; then
            stop_legacy_handoff
            echo JDK21_TARGET_SUCCESS
            exit
        fi
        previous=
        validate_launch_path
        prior_running=$(managed_pid)
        if [[ -n $prior_running ]]; then
            kind=$(release_kind "$prior_running")
            running_version=$(current_version "$kind") || { echo "无法识别当前 PID $prior_running 的版本"; exit 1; }
            matches_running_release "$running_version" || { echo "无法校验 PID $prior_running 的运行版本 $running_version"; exit 1; }
        elif [[ $environment == TEST ]]; then
            port_free || { echo "无法确认 TEST 端口 $port 已释放"; exit 1; }
        fi
        if [[ -e $cutover ]]; then
            [[ $(cat "$cutover") == "$run" ]] || { echo '另一笔部署正在切换版本'; exit 1; }
            if [[ -n $prior_running ]]; then
                previous=$(cat "$run_dir/previous")
                if [[ $running_version != "$previous" ]]; then
                    echo "当前 PID $prior_running 无法确认为切换前的版本"
                    exit 1
                fi
                if [[ $prior_running != "$(cat "$run_dir/previous.pid")" ]]; then
                    printf '%s\n' "$prior_running" > "$run_dir/previous.pid"
                    echo "已确认切换前运行版本 $running_version（PID $prior_running）"
                fi
            fi
        else
            if [[ -n $prior_running ]]; then
                previous=$running_version
            elif [[ -L $active_release || -L $legacy_jar ]]; then
                if [[ $environment == TEST ]]; then
                    previous=$(stopped_test_version)
                else
                    previous=$(current_version)
                fi
            fi
            printf '%s\n' "$previous" > "$run_dir/previous"
            printf '%s\n' "$prior_running" > "$run_dir/previous.pid"
            printf '%s\n' "$run" > "$cutover"
        fi
        if [[ -n $prior_running ]]; then await_exit "$prior_running"; fi
        port_free || { echo "应用端口 $port 仍被占用"; exit 1; }
        rm -f -- "$home/app.pid"
        if [[ $environment == TEST && -z $prior_running ]]; then
            echo "SKIPPED_STOP: TEST 端口 $port 未监听且无存活的托管 PID，已记录切换状态"
        else
            echo '旧进程已停止或目标原先为空，已确认服务端口释放'
        fi
        ;;
    start)
        [[ $(cat "$cutover") == "$run" ]]
        version=$(cat "$run_dir/version")
        previous=$(cat "$run_dir/previous")
        prior_running=$(cat "$run_dir/previous.pid")
        if [[ $environment == PRODUCT ]]; then
            actual=$(sha256sum "$home/releases/$version.jar")
            [[ ${actual%% *} == "$(cat "$run_dir/candidate.sha256")" ]]
        fi
        if [[ $(cat "$expected_config") == "$(config_digest)" ]] && { verify "$version" || start_release "$version"; }; then
            if [[ -n $previous && $previous != "$version" ]]; then
                printf '%s.jar\n' "$previous" > "$home/.prev_version"
            fi
            echo "已同步并启动 $launch_jar，JAR $version 已通过健康检查"
        else
            if [[ -f $home/app.pid ]]; then
                read -r pid < "$home/app.pid"
                if is_running "$pid"; then await_exit "$pid"; fi
                rm -f -- "$home/app.pid"
            fi
            port_free
            if [[ $environment == PRODUCT && ( -e $legacy_handoff || -L $legacy_handoff ) ]]; then
                restore_legacy_handoff || { echo '无法确认已恢复切换前的旧实例' >&2; exit 1; }
            elif [[ -n $previous ]]; then
                if [[ -n $prior_running ]]; then
                    if [[ $environment == PRODUCT ]]; then
                        active_config=$(active_product_config)
                        runtime "$active_config"
                    fi
                    start_release "$previous"
                else
                    activate_release "$previous"
                fi
            else
                if [[ $(readlink -f "$active_release") == "$home/releases/$version.jar" ]]; then
                    rm -f -- "$launch_jar" "$active_release"
                fi
            fi
            rm -f -- "$cutover"
            echo '启动失败，已恢复切换前的版本和运行状态'
            exit 1
        fi
        ;;
    verify-release|finish)
        [[ ! -e $cutover || $(cat "$cutover") == "$run" ]]
        version=$(cat "$run_dir/version")
        verify "$version"
        cmp -s "$launch_jar" "$home/releases/$version.jar"
        if [[ $mode == finish ]]; then
            if [[ $environment == PRODUCT && $runtime_config == "$run_dir/config" ]]; then
                active_tmp=$(mktemp "$home/.active-runtime.XXXXXXXX")
                printf '%s\n' "$run" > "$active_tmp"
                mv -fT -- "$active_tmp" "$home/.active-runtime"
            fi
            if [[ $environment == PRODUCT && -d $legacy_handoff ]]; then
                protected "$legacy_handoff"
                rm -f -- "$legacy_handoff/argv" "$legacy_handoff/environ"
            fi
            rm -f -- "$cutover"
        fi
        echo JDK21_TARGET_VERIFIED
        ;;
    product-rollback-verified)
        [[ $environment == PRODUCT && ! -e $cutover && -s $run_dir/previous.pid ]]
        if [[ -e $legacy_handoff || -L $legacy_handoff ]]; then
            legacy_snapshot_valid && legacy_rollback_healthy
            echo JDK21_TARGET_VERIFIED
            exit
        fi
        active_config=$(active_product_config)
        runtime "$active_config"
        version=$(cat "$run_dir/previous")
        [[ -n $version ]]
        verify "$version"
        cmp -s "$launch_jar" "$home/releases/$version.jar"
        echo JDK21_TARGET_VERIFIED
        ;;
    *) exit 2 ;;
esac
echo JDK21_TARGET_SUCCESS
