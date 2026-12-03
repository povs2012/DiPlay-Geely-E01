#!/system/bin/sh
set -u
BASE=${0%/*}
ACTION=$1
# What the head unit's own binary is expected to hash to. Given as an argument when this is run by
# hand; otherwise left in a file beside the script, because a SHA-256 in hex is sixty-four bytes and
# the root service's command line is two hundred and twenty — long enough that the path alone would
# decide whether the command fits.
EXPECTED_CURRENT_SHA=${2:-}
if [ -z "$EXPECTED_CURRENT_SHA" ] && [ -r "$BASE/firmware-expected" ]; then
  read -r EXPECTED_CURRENT_SHA < "$BASE/firmware-expected"
fi
TARGET="/system/bin/gocsdk"
BACKUP="/system/bin/gocsdk.original"
ROLLBACK="$BASE/gocsdk-operation-rollback"
CANDIDATE="$BASE/gocsdk-spp-uuid128-v2"
STATE="$BASE/firmware-state"
# What the candidate is expected to hash to, written beside it by the build that encrypted it. Read
# rather than written into this script for the same reason the current-system hash is: replacing the
# payload has to replace the pin with it, and a constant left behind makes every install compare the
# new binary against the previous build's value.
CANDIDATE_SHA=""
if [ -r "$BASE/candidate-sha" ]; then
  read -r CANDIDATE_SHA < "$BASE/candidate-sha"
fi
# This uptime's id, written into every state below. The app reads the same file and compares it with
# this, so "is this operation the one still running" is an equality rather than a guess from a clock.
# The file outlives a reboot, and a write interrupted by one would otherwise leave its last stage
# behind to be read as a write happening now. Read with the shell's own builtin so nothing here needs
# a binary present; left empty if it cannot be read, which the app is built to take as "not this
# boot's".
BOOT_ID=""
if [ -r /proc/sys/kernel/random/boot_id ]; then
  read -r BOOT_ID < /proc/sys/kernel/random/boot_id
fi
ORIGIN=
OPTIONS=
RW=0
STOPPED=0
STARTED=0
REPLACED=0
ROLLBACK_SOURCE=
ERROR=operation-failed
ACTIVE_STAGE=validating
FAILED_STAGE=validating

write_state() {
  # `rolling-back` names what the script is doing now, not a step of the operation, so it is written
  # as the stage but never as the step the operation got to. The app draws the last step it was told
  # about, and a rollback that named itself there would erase the step that failed.
  if [ "$1" != "failed" ] && [ "$1" != "rolling-back" ]; then
    ACTIVE_STAGE="$1"
  fi
  {
    echo "action=$ACTION"
    echo "stage=$1"
    echo "last_stage=$ACTIVE_STAGE"
    echo "detail=$2"
    echo "boot=$BOOT_ID"
  } > "$STATE.new"
  chmod 644 "$STATE.new" 2>/dev/null || true
  mv -f "$STATE.new" "$STATE"
}
fail() {
  FAILED_STAGE="$ACTIVE_STAGE"
  ERROR="$1"
  echo "error=$1"
  exit 1
}
hash_file() {
  output=$(busybox sha256sum "$1" 2>/dev/null) || output=$(sha256sum "$1" 2>/dev/null) || return 0
  set -- $output
  [ "$#" -gt 0 ] && echo "$1"
}
read_mount() {
  ORIGIN=
  OPTIONS=
  COUNT=0
  while read dev point fstype opts rest; do
    if [ "$point" = "/system" ]; then
      ORIGIN="$dev"
      OPTIONS="$opts"
      COUNT=$((COUNT + 1))
    fi
  done < /proc/mounts
  [ "$COUNT" -eq 1 ] || fail system-mount-entry-not-unique
  case "$ORIGIN" in /dev/*) ;; *) fail system-mount-source-invalid ;; esac
}
mount_has() {
  read_mount
  case ",$OPTIONS," in *,"$1",*) return 0 ;; *) return 1 ;; esac
}
remount_rw() {
  read_mount
  mount -o remount,rw "$ORIGIN" /system || fail remount-rw-failed
  mount_has rw || fail remount-rw-not-observed
  RW=1
}
remount_ro() {
  [ "$RW" -eq 1 ] || return 0
  sync
  mount -o remount,ro "$ORIGIN" /system || return 1
  mount_has ro || return 1
  RW=0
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
      ""|"$TARGET"|"$TARGET (deleted)"|\
        "$CANDIDATE"|"$CANDIDATE (deleted)") ;;
      */gocsdk*) return 0 ;;
    esac
  done
  return 1
}
wait_stopped() {
  attempt=0
  while has_process "$TARGET" && [ "$attempt" -lt 12 ]; do
    attempt=$((attempt + 1))
    sleep 1
  done
  ! has_process "$TARGET"
}
wait_started() {
  attempt=0
  while [ "$attempt" -lt 15 ]; do
    if [ "$(/system/bin/getprop init.svc.gocsdk)" = "running" ] &&
      has_process "$TARGET"; then
      return 0
    fi
    attempt=$((attempt + 1))
    sleep 1
  done
  return 1
}
install_file() {
  source="$1"
  expected="$2"
  write_state copying-target "$ACTION"
  cp "$source" "$TARGET.new" || fail target-copy-failed
  chown 0:0 "$TARGET.new" || fail target-chown-failed
  chmod 700 "$TARGET.new" || fail target-chmod-failed
  write_state verifying-target staging
  [ "$(hash_file "$TARGET.new")" = "$expected" ] ||
    fail target-staging-hash-mismatch
  mv -f "$TARGET.new" "$TARGET" || fail target-move-failed
  REPLACED=1
  sync
  write_state verifying-target installed-file
  [ "$(hash_file "$TARGET")" = "$expected" ] ||
    fail target-final-hash-mismatch
}
cleanup() {
  rc=$?
  trap - 0 1 2 15
  if [ "$rc" -ne 0 ] && [ "$REPLACED" -eq 1 ] &&
    [ -n "$ROLLBACK_SOURCE" ]; then
    write_state rolling-back "$ERROR"
    if [ "$STARTED" -eq 1 ]; then
      if /system/bin/stop gocsdk >/dev/null 2>&1 && wait_stopped; then
        STARTED=0
        STOPPED=1
      else
        ERROR=rollback-system-stop-failed
        rc=1
      fi
    fi
    if [ "$STARTED" -eq 0 ]; then
      if [ "$RW" -ne 1 ]; then
        if mount -o remount,rw "$ORIGIN" /system >/dev/null 2>&1; then
          RW=1
        else
          ERROR=rollback-remount-rw-failed
          rc=1
        fi
      fi
      if [ "$RW" -eq 1 ]; then
        if cp "$ROLLBACK_SOURCE" "$TARGET.recover" >/dev/null 2>&1 &&
          chown 0:0 "$TARGET.recover" >/dev/null 2>&1 &&
          chmod 700 "$TARGET.recover" >/dev/null 2>&1 &&
          mv -f "$TARGET.recover" "$TARGET" >/dev/null 2>&1; then
          sync
          if [ "$(hash_file "$TARGET")" != "$CURRENT_SHA" ]; then
            ERROR=rollback-final-hash-mismatch
            rc=1
          fi
        else
          ERROR=rollback-target-restore-failed
          rc=1
        fi
      fi
    fi
  fi
  if [ "$RW" -eq 1 ]; then
    rm -f "$TARGET.new" "$TARGET.recover" "$BACKUP.new"
    if ! remount_ro; then
      ERROR=cleanup-remount-ro-failed
      FAILED_STAGE=remounting-ro
      rc=1
    fi
  fi
  if [ "$STOPPED" -eq 1 ]; then
    if ! /system/bin/start gocsdk >/dev/null 2>&1 || ! wait_started; then
      ERROR=cleanup-system-restart-failed
      FAILED_STAGE=starting-service
      rc=1
    fi
  fi
  rm -f "$ROLLBACK" "$ROLLBACK.new"
  if [ "$rc" -ne 0 ]; then
    ACTIVE_STAGE="$FAILED_STAGE"
    write_state failed "$ERROR"
  fi
  exit "$rc"
}
trap cleanup 0 1 2 15

write_state validating current-system
CURRENT_SHA=$(hash_file "$TARGET")
[ -n "$CURRENT_SHA" ] || fail current-system-goc-unreadable
# Its own reason, not "changed": an absent expectation is the caller's file not having arrived, and
# saying the head unit's binary moved would send the reader to look at the wrong machine.
[ -n "$EXPECTED_CURRENT_SHA" ] || fail expected-sha-missing
[ "$CURRENT_SHA" = "$EXPECTED_CURRENT_SHA" ] ||
  fail current-system-goc-changed
BACKUP_EXISTS=0
BACKUP_SHA=
if [ -f "$BACKUP" ]; then
  BACKUP_EXISTS=1
  BACKUP_SHA=$(hash_file "$BACKUP")
  [ -n "$BACKUP_SHA" ] || fail backup-hash-unreadable
fi
! has_process "$CANDIDATE" || fail candidate-process-already-running
! has_foreign_goc || fail foreign-goc-running

case "$ACTION" in
  install)
    # Its own reason: an absent pin is the build's file not having arrived, and saying the candidate
    # changed would send the reader to look at the binary instead of at what was packaged with it.
    [ -n "$CANDIDATE_SHA" ] || fail candidate-sha-missing
    [ "$(hash_file "$CANDIDATE")" = "$CANDIDATE_SHA" ] ||
      fail candidate-payload-hash-mismatch
    [ "$CURRENT_SHA" != "$CANDIDATE_SHA" ] || fail candidate-already-installed
    SOURCE="$CANDIDATE"
    EXPECTED="$CANDIDATE_SHA"
    ;;
  restore)
    [ "$BACKUP_EXISTS" -eq 1 ] || fail backup-missing
    SOURCE="$BACKUP"
    EXPECTED="$BACKUP_SHA"
    ;;
  *) fail invalid-operation ;;
esac

write_state preparing-rollback current-system
cp -p "$TARGET" "$ROLLBACK.new" || fail rollback-copy-failed
[ "$(hash_file "$ROLLBACK.new")" = "$CURRENT_SHA" ] ||
  fail rollback-copy-hash-mismatch
mv -f "$ROLLBACK.new" "$ROLLBACK" || fail rollback-move-failed
ROLLBACK_SOURCE="$ROLLBACK"
write_state remounting-rw system
remount_rw
if [ "$ACTION" = "install" ]; then
  if [ "$BACKUP_EXISTS" -eq 0 ]; then
    write_state backing-up original-system
    cp -p "$TARGET" "$BACKUP.new" || fail backup-copy-failed
    [ "$(hash_file "$BACKUP.new")" = "$CURRENT_SHA" ] ||
      fail backup-copy-hash-mismatch
    mv "$BACKUP.new" "$BACKUP" || fail backup-move-failed
    sync
  fi
fi
write_state stopping-service gocsdk
/system/bin/stop gocsdk || fail system-stop-failed
STOPPED=1
wait_stopped || fail system-process-still-running
install_file "$SOURCE" "$EXPECTED"
write_state remounting-ro system
remount_ro || fail remount-ro-failed
write_state starting-service gocsdk
/system/bin/start gocsdk || fail system-start-failed
STARTED=1
STOPPED=0
# The last thing checked is that init can run what was written: the service comes back up and stays
# up. Whether the reserved socket is listening afterwards is deliberately not part of this. That is a
# property of the running car -- it is there when the vendor stack has a reason to open it -- and not
# of the file that was installed, which is already pinned by hash twice above. Hanging a reboot off
# that question made an install that had done everything it promised wait twenty seconds and then
# restart the driver's head unit for a reason the install did not cause.
wait_started || fail system-start-not-observed
if [ "$ACTION" = "install" ]; then
  write_state completed installed
  echo 'result=installed'
else
  write_state completed restored
  echo 'result=restored'
fi
STARTED=0
exit 0
