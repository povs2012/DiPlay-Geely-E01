#!/system/bin/sh
set -u
BASE=${0%/*}
OWNER=$1
CANDIDATE="$BASE/gocsdk-spp-uuid128-v2"
STATE="$BASE/temporary-state"
STOP_FILE="$BASE/temporary-stop"
SYSTEM_GOC="/system/bin/gocsdk"
# Read beside the candidate, the way the other two scripts do: the build writes it from the payload
# bytes, so a replaced payload brings its own hash instead of being checked against a constant that
# went stale with it. A constant here made every temporary swap fail with `candidate-hash-mismatch`
# after a payload change, without anything in the message pointing at the build.
EXPECTED=""
if [ -r "$BASE/candidate-sha" ]; then
  read -r EXPECTED < "$BASE/candidate-sha"
fi
FINAL_STATE=restored
FINAL_DETAIL=system-restored

write_state() {
  {
    echo "state=$1"
    echo "detail=$2"
  } > "$STATE"
  chmod 644 "$STATE" 2>/dev/null || true
}
hash_file() {
  output=$(busybox sha256sum "$1" 2>/dev/null) || output=$(sha256sum "$1" 2>/dev/null) || return 0
  set -- $output
  [ "$#" -gt 0 ] && echo "$1"
}
pids_for_exe() {
  for proc in /proc/[0-9]*; do
    exe=$(busybox readlink "$proc/exe" 2>/dev/null)
    if [ "$exe" = "$1" ] || [ "$exe" = "$1 (deleted)" ]; then
      echo "${proc##*/}"
    fi
  done
}
has_process() {
  [ -n "$(pids_for_exe "$1")" ]
}
has_foreign_goc() {
  for proc in /proc/[0-9]*; do
    exe=$(busybox readlink "$proc/exe" 2>/dev/null)
    case "$exe" in
      ""|"$SYSTEM_GOC"|"$SYSTEM_GOC (deleted)"|\
        "$CANDIDATE"|"$CANDIDATE (deleted)") ;;
      */gocsdk*) return 0 ;;
    esac
  done
  return 1
}
has_spp_listener() {
  busybox grep -q 'goc_spp' /proc/net/unix 2>/dev/null
}
kill_candidate() {
  pids_for_exe "$CANDIDATE" | while read pid; do
    kill "$pid" 2>/dev/null || true
  done
  sleep 1
  pids_for_exe "$CANDIDATE" | while read pid; do
    kill -9 "$pid" 2>/dev/null || true
  done
}
restore_system() {
  write_state restoring cleanup
  kill_candidate
  /system/bin/start gocsdk 2>/dev/null || true
  attempt=0
  while [ "$attempt" -lt 12 ]; do
    if [ "$(/system/bin/getprop init.svc.gocsdk)" = "running" ] &&
      has_process "$SYSTEM_GOC"; then
      write_state "$FINAL_STATE" "$FINAL_DETAIL"
      return 0
    fi
    attempt=$((attempt + 1))
    sleep 1
  done
  write_state failed system-restore-failed
  return 1
}
finish() {
  rc=$?
  trap - 0 1 2 15
  restore_system || rc=1
  exit "$rc"
}

case "$OWNER" in
  *[!0-9]*|'') write_state failed invalid-owner; exit 1 ;;
esac
case "$(/system/bin/id 2>/dev/null)" in
  uid=0*) ;;
  *) write_state failed root-required; exit 1 ;;
esac
trap finish 0 1 2 15
write_state starting verifying-candidate
[ -n "$EXPECTED" ] ||
  { FINAL_STATE=failed; FINAL_DETAIL=candidate-sha-missing; exit 1; }
[ "$(hash_file "$CANDIDATE")" = "$EXPECTED" ] ||
  { FINAL_STATE=failed; FINAL_DETAIL=candidate-hash-mismatch; exit 1; }
! has_process "$CANDIDATE" ||
  { FINAL_STATE=failed; FINAL_DETAIL=candidate-already-running; exit 1; }
! has_foreign_goc ||
  { FINAL_STATE=failed; FINAL_DETAIL=foreign-goc-running; exit 1; }
/system/bin/stop gocsdk ||
  { FINAL_STATE=failed; FINAL_DETAIL=system-stop-failed; exit 1; }
attempt=0
while has_process "$SYSTEM_GOC" && [ "$attempt" -lt 12 ]; do
  attempt=$((attempt + 1))
  sleep 1
done
! has_process "$SYSTEM_GOC" ||
  { FINAL_STATE=failed; FINAL_DETAIL=system-process-still-running; exit 1; }
! has_spp_listener ||
  { FINAL_STATE=failed; FINAL_DETAIL=stale-spp-listener; exit 1; }

write_state starting launching-candidate
"$CANDIDATE" </dev/null >/dev/null 2>&1 &
attempt=0
while [ "$attempt" -lt 20 ]; do
  if has_process "$CANDIDATE" && has_spp_listener; then
    write_state ready candidate-listening
    break
  fi
  attempt=$((attempt + 1))
  sleep 1
done
if [ "$attempt" -ge 20 ]; then
  FINAL_STATE=failed
  FINAL_DETAIL=candidate-not-ready
  exit 1
fi

elapsed=0
while kill -0 "$OWNER" 2>/dev/null &&
  [ ! -f "$STOP_FILE" ] &&
  [ "$elapsed" -lt 900 ]; do
  if ! has_process "$CANDIDATE"; then
    FINAL_STATE=failed
    FINAL_DETAIL=candidate-exited
    exit 1
  fi
  elapsed=$((elapsed + 1))
  sleep 1
done
rm -f "$STOP_FILE"
exit 0
