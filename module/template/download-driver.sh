#!/system/bin/sh
# shellcheck shell=ksh
# Android's content CLI reports the inserted row only through a separate query. A random
# title lets us cancel even when the WebUI disappears while the insert is still running.
set -u
umask 077
module=@MODULE_ID@
root=/data/adb/$module/drivers
cache=/storage/emulated/0/Android/data/com.android.shell/cache/$module
uri=content://downloads/my_downloads
[ -d "$root" ] && [ ! -L "$root" ] || exit 1

owner() {
    timeout -k 2 15 su 2000 sh -c "exec /system/bin/content $1" 2>&1
}

select_job() {
    key=$1
    case "$key" in *[!0-9a-f]*|'') return 1;; esac
    [ "${#key}" = 32 ] || return 1
    job=$root/.transfer-$key
    [ -d "$job" ] && [ ! -L "$job" ] || return 1
    tag=$module-$key
    where="--where \"title='$tag'\""
    space=$cache/$key
    src=$space/driver.zip
    dst=$job/driver.zip
}

query() {
    owner "query --user 0 --uri $uri --projection title:status:total_bytes $where"
}

# Some providers remove only the row. Never trust a path returned by a provider for deletion.
discard() {
    reply=$(owner "delete --user 0 --uri $uri $where") || return 1
    [ -z "$reply" ] || return 1
    reply=$(query) || return 1
    [ "$reply" = 'No result found.' ] || return 1
    # HyperOS can leave resume metadata alongside the ZIP. Clean only this transfer's directory.
    if [ -d "$space" ] && [ ! -L "$space" ]; then
        rm -f "${space:?}"/* "$space"/.[!.]* "$space"/..?* || return 1
        rmdir "$space" || return 1
    fi
    rm -f "$job/enqueued"
}

release() {
    rm -f "$dst" "$job/live"
    rmdir "$job" 2>/dev/null
}

if [ "${1:-}" = recover ]; then
    for dir in "$root"/.transfer-*; do
        select_job "${dir##*/.transfer-}" || continue
        (
            flock -n 9 || exit 0
            if [ -f "$job/enqueued" ]; then discard || exit 1; fi
            release
        ) 9<"$job"
    done
    exit 0
fi

[ "$#" = 4 ] && [ "$1" = fetch ] && select_job "$2" || exit 1
size=$3
url=$4
case "$size" in ''|*[!0-9]*) exit 1;; esac
[ "$size" -gt 0 ] && [ "$size" -le 536870912 ] || exit 1
case "$url" in https://github.com/*/releases/download/*/*) ;; *) exit 1;; esac

active() { [ -f "$job/live" ]; }

download() {
    active && [ ! -e "$space" ] && [ ! -L "$space" ] || return 1
    : > "$job/enqueued" || return 1
    # Keep the URL out of the second shell's command text. The content CLI escapes colons.
    reply=$(printf '%s' "$url" | sed 's/:/\\:/g' | owner "insert --user 0 --uri $uri \
        --bind \"uri:s:\$(cat)\" --bind title:s:$tag --bind is_public_api:b:true \
        --bind destination:i:4 --bind 'hint:s:file\\://$src' --bind visibility:i:2 \
        --bind is_visible_in_downloads_ui:b:false --bind notificationpackage:s:com.android.shell \
        --bind mimetype:s:application/zip") || return 1
    [ -z "$reply" ] || return 1
    deadline=$((SECONDS+300))
    while active && [ "$SECONDS" -lt "$deadline" ]; do
        row=$(query) || return 1
        case "$row" in "Row: 0 title=$tag, status="*", total_bytes="*) ;; *) return 1;; esac
        total=${row##*total_bytes=}
        case "$total" in -1|0|"$size") ;; *) return 1;; esac
        code=${row#*status=}
        case "${code%%,*}" in
            200)
                active && [ -f "$src" ] && [ ! -L "$src" ] || return 1
                (set -C; head -c "$((size+1))" "$src" > "$dst") || return 1
                [ "$(wc -c < "$dst")" -eq "$size" ] && active || return 1
                return 0;;
            19[0-9]) sleep .3;;
            *) return 1;;
        esac
    done
    return 1
}

(
    flock -n 9 || exit 1
    result=1
    if download; then
        result=0
        echo READY
    fi
    # Failed removal keeps enqueued and its directory for recovery on the next launch.
    if [ -f "$job/enqueued" ]; then discard || discard || true; fi
    # Keep the root snapshot locked through extraction, independently of the provider.
    if [ "$result" = 0 ]; then
        deadline=$((SECONDS+300))
        while active && [ "$SECONDS" -lt "$deadline" ]; do sleep .2; done
    fi
    release
    exit "$result"
) 9<"$job"
