#!/usr/bin/env bash
# Install this fixed-purpose control on the Nginx host as a root-owned executable.
set -euo pipefail
export PATH=/usr/sbin:/usr/bin:/sbin:/bin

route=/etc/nginx/quizmaker/backend-active.conf
probe_log=/var/log/nginx/quizmaker-rollout.log

fail() {
    printf 'Nginx rollout control: %s\n' "$1" >&2
    exit 1
}

read_route() {
    local content
    content=$(cat -- "$route" 2>/dev/null) || fail 'managed backend upstream is unavailable'
    case "$content" in
        'server 127.0.0.1:8080;') echo 8080 ;;
        'server 127.0.0.1:18080;') echo 18080 ;;
        *) fail 'managed backend upstream is invalid' ;;
    esac
}

check_config() {
    local configuration
    configuration=$(nginx -T 2>/dev/null) || fail 'configuration test failed'
    # A finite worker shutdown timeout can close a request during the handoff.
    if grep -Eq '(^|[[:space:];{}])worker_shutdown_timeout([[:space:];{}]|$)' \
        <<< "$(sed 's/#.*//' <<< "$configuration")"; then
        fail 'remove the worker shutdown timeout before a graceful rollout'
    fi
}

case "${1:-}:$#" in
    port:1)
        read_route
        ;;
    check:1)
        read_route >/dev/null
        check_config
        ;;
    workers:1)
        master=$(cat /run/nginx.pid 2>/dev/null) || fail 'master PID is unavailable'
        [[ "$master" =~ ^[1-9][0-9]*$ ]] || fail 'invalid master PID'
        children=$(cat "/proc/$master/task/$master/children" 2>/dev/null) || fail 'could not observe worker generation'
        found=false
        for child in $children; do
            [[ "$child" =~ ^[1-9][0-9]*$ ]] || fail 'invalid worker PID'
            stat=$(cat "/proc/$child/stat" 2>/dev/null) || continue
            title=$(tr '\0' ' ' 2>/dev/null < "/proc/$child/cmdline") || continue
            case "$title" in
                'nginx: worker process is shutting down'*) state=draining ;;
                'nginx: worker process'*) state=active ;;
                *) continue ;;
            esac
            # Start time (field 22) distinguishes a recycled PID from the original worker.
            read -r -a fields <<< "${stat##*) }"
            [[ "${fields[19]:-}" =~ ^[0-9]+$ ]] || fail 'invalid worker start time'
            printf '%s:%s %s\n' "$child" "${fields[19]}" "$state"
            found=true
        done
        [[ "$found" == true ]] || fail 'no worker generation was observed'
        ;;
    switch:2)
        case "$2" in 8080|18080) ;; *) fail 'invalid backend port' ;; esac
        previous=$(read_route)
        check_config
        stage=$(mktemp "${route}.XXXXXXXX")
        trap 'rm -f -- "$stage"' EXIT
        printf 'server 127.0.0.1:%s;\n' "$2" > "$stage"
        chmod 0644 "$stage"
        mv -f -- "$stage" "$route"
        if ! nginx -t -q >/dev/null 2>&1 || ! nginx -s reload >/dev/null 2>&1; then
            printf 'server 127.0.0.1:%s;\n' "$previous" > "$stage"
            chmod 0644 "$stage"
            mv -f -- "$stage" "$route"
            fail 'switch could not be confirmed'
        fi
        ;;
    verify:3)
        [[ "$2" =~ ^[a-f0-9]{32}$ ]] || fail 'invalid probe marker'
        case "$3" in 8080|18080) ;; *) fail 'invalid backend port' ;; esac
        tail -c 65536 -- "$probe_log" 2>/dev/null | grep -Fx -- "$2 127.0.0.1:$3 200" >/dev/null
        ;;
    *) fail 'unsupported operation' ;;
esac
