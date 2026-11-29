#!/bin/bash
# Observe only direct PID-owned TCP sockets; never transmit full Docker inspect.
hz=$(getconf CLK_TCK 2>/dev/null || printf 100)
boot=$(awk '/^btime /{print $2}' /proc/stat)
hostns=$(readlink /proc/1/ns/net 2>/dev/null)
for item in "$@"; do
  IFS=: read -r pid cid init <<< "$item"
  case "$pid:$init" in *[!0-9:]*|:*|*:) continue;; esac
  [[ "$cid" =~ ^[0-9a-f]{64}$ ]] || continue
  status=unknown
  start=$(sed 's/^.*) //' "/proc/$pid/stat" 2>/dev/null | awk '{print $20}')
  initstart=$(sed 's/^.*) //' "/proc/$init/stat" 2>/dev/null | awk '{print $20}')
  ns=$(readlink "/proc/$pid/ns/net" 2>/dev/null)
  initns=$(readlink "/proc/$init/ns/net" 2>/dev/null)
  cg=$(cat "/proc/$pid/cgroup" 2>/dev/null)
  initcg=$(cat "/proc/$init/cgroup" 2>/dev/null)
  active=$(timeout 4 docker inspect --format '{{.State.Pid}}' "$cid" 2>/dev/null)
  if [ -n "$start" ] && [ -n "$initstart" ] && [ -n "$ns" ] && [ "$ns" = "$initns" ] && [ "$ns" != "$hostns" ] && [ "$active" = "$init" ] && [[ "$cg" == *"$cid"* ]] && [[ "$initcg" == *"$cid"* ]]; then
    out=$(timeout 4 nsenter -t "$pid" -n -- ss -lntpH 2>/dev/null); rc=$?
    ports=$(timeout 4 docker inspect --format '{{json .NetworkSettings.Ports}}' "$cid" 2>/dev/null)
    after=$(sed 's/^.*) //' "/proc/$pid/stat" 2>/dev/null | awk '{print $20}')
    initafter=$(sed 's/^.*) //' "/proc/$init/stat" 2>/dev/null | awk '{print $20}')
    activeafter=$(timeout 4 docker inspect --format '{{.State.Pid}}' "$cid" 2>/dev/null)
    if [ "$rc" = 0 ] && [ "$start" = "$after" ] && [ "$initstart" = "$initafter" ] && [ "$activeafter" = "$init" ] && [ "$cg" = "$(cat "/proc/$pid/cgroup" 2>/dev/null)" ] && [ "$initcg" = "$(cat "/proc/$init/cgroup" 2>/dev/null)" ] && [ "$ns" = "$(readlink "/proc/$pid/ns/net" 2>/dev/null)" ] && [ "$ns" = "$(readlink "/proc/$init/ns/net" 2>/dev/null)" ] && [ -n "$ports" ]; then
      epoch=0
      case "$boot:$hz:$start" in *[!0-9:]*|::*|*:0:*) ;; *) epoch=$((boot+start/hz));; esac
      printf 'DOCKER_PROC\t%s\t%s\t%s\t%s\t%s\t%s\n' "$pid" "$cid" "$start" "$ns" "$epoch" "$(printf %s "$ports" | base64 | tr -d '\n')"
      printf '%s\n' "$out" | awk -v p="$pid" '$0 ~ ("pid=" p "[,)]") {x=$4; port=x; sub(/^.*:/,"",port); sub(/:[^:]*$/,"",x); if(port ~ /^[0-9]+$/) printf "DOCKER_LISTENER\t%s\t%s\t%s\n",p,x,port}'
      status=observed
    fi
  fi
  printf 'DOCKER_LISTENER_STATUS\t%s\t%s\n' "$pid" "$status"
done
printf 'DOCKER_END\n'
