# Sourced by the TheOne JDK 21 JAR runner.
settings_dir=${BASH_SOURCE[0]%/*}
source "$settings_dir/runtime.defaults"
source "$settings_dir/runtime.env"

APP_ARGS="--spring.profiles.active=$profile ${APP_ARGS:-}"
