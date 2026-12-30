#!/usr/bin/env bash
# Exercise the installed worker with a local DownloadProvider stand-in. No device or network needed.
set -eu
worker=$1
work=$(mktemp -d /tmp/driver-worker.XXXXXX)
pid=
cleanup() {
    if [ -n "$pid" ]; then kill "$pid" 2>/dev/null || true; fi
    rm -r "$work"
}
trap cleanup EXIT

# Keep both file roots in the sandbox. The mock provider deliberately never cleans files.
sed -e "s|^root=.*|root=$work/root|" -e "s|^cache=.*|cache=$work/cache|" \
    -e "s|/system/bin/content|$work/content|" "$worker" > "$work/worker"
cd "$work"
grep -Fxq "root=$work/root" worker
grep -Fxq "cache=$work/cache" worker
mkdir root cache
export PATH="$work:$PATH"
cat > ./timeout <<'SH'
#!/bin/sh
shift 3
exec "$@"
SH
cat > ./su <<'SH'
#!/bin/sh
[ "$1" = 2000 ] || exit 1
shift
exec "$@"
SH
cat > ./flock <<'SH'
#!/bin/sh
test ! -e busy
SH
cat > content <<'SH'
#!/bin/sh
set -eu
case "$1" in
    insert)
        for arg in "$@"; do
            case "$arg" in
                uri:s:*) printf '%s' "$arg" > received;;
                title:s:*) printf '%s' "${arg#title:s:}" > row;;
            esac
        done
        mkdir "$space"
        printf '%s' "$payload" > "$space/driver.zip"
        touch "$space/.driver.zip.js"
        if [ -e cancel ]; then rm "$job/live"; fi;;
    query|delete)
        if [ ! -e row ]; then
            if [ "$1" = query ]; then echo 'No result found.'; fi
            exit 0
        fi
        tag=$(cat row)
        case "$*" in *"--where title='$tag'") ;; *) exit 1;; esac
        if [ "$1" = delete ]; then
            [ ! -e unavailable ] || exit 1
            rm row
        else
            echo "Row: 0 title=$tag, status=$status, total_bytes=$total"
        fi;;
    *) exit 1;;
esac
SH
chmod +x content flock timeout su
key=0123456789abcdef0123456789abcdef
url="https://github.com/owner/repo/releases/download/v1/it's%20a&b.zip"
export job="root/.transfer-$key" space="cache/$key" payload=abcd status=200 total=4
mkdir cache/other
touch cache/other/driver.zip root/index.json

start() {
    mkdir "$job"
    touch "$job/live"
    bash worker fetch "$key" 4 "$url" > events &
    pid=$!
}

clean() {
    test ! -e "$job"
    test ! -e "$space"
    test ! -e row
    test -f cache/other/driver.zip
    test -f root/index.json
}

rejected() {
    start
    if wait "$pid"; then echo 'Unexpected successful transfer' >&2; exit 1; fi
    pid=
    test ! -s events
}

start
for ((i=0; i<150; ++i)); do
    if grep -q '^READY$' events 2>/dev/null; then break; fi
    sleep .02
done
grep -Fxq READY events
test "$(cat received)" = "uri:s:https\\${url#https}"
test "$(cat "$job/driver.zip")" = abcd
touch busy
bash worker recover
test -f "$job/live"
rm busy "$job/live"
wait "$pid"
pid=
clean

touch cancel
rejected
rm cancel
clean
for payload in abc abcde; do rejected; clean; done
payload=abcd
total=5
rejected
clean
total=4
status=404
rejected
clean

# Failure to delete must retain ownership information until a later successful recovery.
touch unavailable
rejected
test -e "$job/enqueued"
test -e row
rm unavailable
bash worker recover
clean
echo 'Download worker verification passed'
