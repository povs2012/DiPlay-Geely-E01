#!/system/bin/sh
# Runs the patched gocsdk out of the app's own files and leaves it running.
#
# This is the hijack half of the car hop, and it is deliberately not the swap: nothing here puts the
# head unit's own service back when the caller goes away. `hijack` stops the car's `gocsdk`, starts the
# candidate from the payload directory, waits for the reserved socket, and then stays alive as the
# candidate's parent until it is asked to stop or the candidate dies. `unhijack` kills the candidate
# and starts the car's own service again. `restart` is the third: the app replaced the payload while a
# hijack was up, and the candidate the phone talks to has to become the one that is on disk now. A
# reboot ends any of them, because nothing here ever writes /system.
set -u
BASE=${0%/*}
ACTION=${1:-}
# This script's own path, for the one thing a restart has to find by hand: the watcher an earlier
# hijack left behind. Absolute when the caller is the app (the root bridge sends an absolute path and
# refuses anything else); left as given when it is not, and then the watcher is simply not matched --
# with a relative `$0` every other file this script opens is wrong too, so that is already broken.
SELF_PATH=$0
case "$SELF_PATH" in
  /*) ;;
  *) SELF_PATH="$BASE/${SELF_PATH##*/}" ;;
esac
CANDIDATE="$BASE/gocsdk-spp-uuid128-v2"
STATE="$BASE/hijack-state"
STOP_FILE="$BASE/hijack-stop"
SYSTEM_GOC="/system/bin/gocsdk"
EXPECTED=""
if [ -r "$BASE/candidate-sha" ]; then
  read -r EXPECTED < "$BASE/candidate-sha"
fi
ERROR=hijack-failed
CHANGED=0
WATCHER_KILLED=0
# This uptime's id, written into every state file below. The app reads the same file and compares it
# with this, so "was this written by this boot" is an equality rather than a guess from the clock: a
# head unit whose clock is wrong (or was reset by a battery pull) otherwise makes the previous uptime's
# state file read as this one's, and the app opens a session on whichever process holds the socket --
# the head unit's own. Read with the shell's own builtin so nothing here needs a binary to be present;
# left empty if it cannot be read, which the app is built to take as "not this boot's".
BOOT_ID=""
if [ -r /proc/sys/kernel/random/boot_id ]; then
  read -r BOOT_ID < /proc/sys/kernel/random/boot_id
fi

write_state() {
  {
    echo "state=$1"
    echo "detail=$2"
    echo "boot=$BOOT_ID"
    # Which payload the process this file describes was started from.
    #
    # The app compares it with the pin its own build ships: equal means what is running is this
    # build's candidate, different means the payload was replaced after this start and the process
    # is the previous one. Absent -- a file an earlier version of this script wrote -- reads the
    # same as different, which is the answer that gets the new binary installed.
    [ -z "$EXPECTED" ] || echo "candidate_sha=$EXPECTED"
  } > "$STATE.new" 2>/dev/null
  chmod 644 "$STATE.new" 2>/dev/null || true
  mv -f "$STATE.new" "$STATE" 2>/dev/null || true
}
fail() {
  ERROR="$1"
  write_state failed "$1"
  exit 1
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
# A candidate started from the file that is here *now*.
#
# `pids_for_exe` also matches a process whose exe reads " (deleted)", which is the right answer for
# killing one and the wrong answer for this question: replacing the payload leaves the previous
# binary running under this name, and reporting it as the candidate would say the file on disk is up
# while the socket is held by the one it replaced -- so a hijack after a payload swap would hand the
# session the old binary and never run the new one until something else killed it.
has_live_candidate() {
  for proc in /proc/[0-9]*; do
    if [ "$(busybox readlink "$proc/exe" 2>/dev/null)" = "$CANDIDATE" ]; then
      return 0
    fi
  done
  return 1
}
# The watcher an earlier `hijack` left behind, if it is still alive.
#
# A restart has to take it down before it can replace the candidate. That loop ends when the candidate
# it started disappears, and what follows the loop is `restore_system` -- so killing the candidate
# first would have the old watcher bring the head unit's own service back up underneath the new
# candidate. SIGKILL, not SIGTERM: its trap is the very thing that would do that.
#
# Found by the command line the root bridge sends, `/system/bin/sh <this script> <action>`, which is
# the only handle on it: the watcher is not a file, and it is not the caller's child. Both action
# words are matched, because a watcher left by a `restart` is a watcher too -- it is sitting in the
# same loop, and missing it is what makes the second payload swap fail: this script kills the
# candidate, that watcher's loop ends, and `restore_system` puts the head unit's own binary back
# underneath the candidate this run is about to start.
kill_previous_watcher() {
  self=$$
  for proc in /proc/[0-9]*; do
    pid=${proc##*/}
    [ "$pid" = "$self" ] && continue
    cmd=$(busybox tr '\000' ' ' < "$proc/cmdline" 2>/dev/null) || continue
    case "$cmd" in
      *"$SELF_PATH hijack "*|*"$SELF_PATH restart "*)
        kill -9 "$pid" 2>/dev/null || true
        WATCHER_KILLED=1
        ;;
    esac
  done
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
start_system() {
  /system/bin/start gocsdk 2>/dev/null || true
  attempt=0
  while [ "$attempt" -lt 12 ]; do
    if [ "$(/system/bin/getprop init.svc.gocsdk)" = "running" ] &&
      has_process "$SYSTEM_GOC"; then
      return 0
    fi
    attempt=$((attempt + 1))
    sleep 1
  done
  return 1
}
restore_system() {
  write_state restoring cleanup
  kill_candidate
  start_system
}
# A failure that has already stopped the head unit's own service puts it back, so a hijack that does
# not come up never leaves the car with no gocsdk at all. The reason it failed is written again after
# the restore, because the restore is what would otherwise bury it -- and when the restore is the thing
# that failed, that is what the caller is told instead.
finish() {
  rc=$?
  trap - 0 1 2 15
  if [ "$rc" -ne 0 ] && [ "$CHANGED" -eq 1 ]; then
    if restore_system; then
      write_state failed "$ERROR"
    else
      # start_system could not bring the car's own service back inside its budget, so the head unit now
      # has no gocsdk at all. That is the one thing the caller has to be able to read here, and a state
      # file naming the earlier reason would bury it. Same shape as the automatic exit below.
      write_state failed system-restore-failed
    fi
  fi
  exit "$rc"
}
trap finish 0 1 2 15

# The candidate is up, and this script is what keeps it that way: it stays alive as the candidate's
# parent and puts the head unit's own service back only when asked to or when the candidate dies.
# There is no timeout and no owner to watch -- this is the state the caller wants kept, not one
# session's borrow.
#
# Shared by the two ways of arriving here, the one that just started a candidate and the one that
# took over a candidate already running, because the second is not a lesser state. A watcher is what
# brings `gocsdk` back when the candidate falls over; leaving without one arms a car to have no
# service at all the first time the candidate dies.
reside() {
  while has_process "$CANDIDATE" && [ ! -f "$STOP_FILE" ]; do
    sleep 2
  done
  rm -f "$STOP_FILE" 2>/dev/null || true
  # The head unit's own service has to be back for this to be called restored. When it is not, saying
  # so is the difference between a driver who reboots and a state file that lies: `unhijack` has
  # always checked this, and this automatic exit was the one path that did not.
  if restore_system; then
    write_state restored stopped
    exit 0
  fi
  # The restore was just tried. The trap would run the same thing again and then write the default
  # reason over this one; what the caller has to be able to read is that the head unit is now left
  # with no gocsdk at all, until a reboot starts its own.
  trap - 0 1 2 15
  write_state failed system-restore-failed
  exit 1
}

case "$(/system/bin/id 2>/dev/null)" in
  uid=0*) ;;
  *) fail root-required ;;
esac

case "$ACTION" in
  hijack|restart) ;;
  unhijack)
    write_state restoring stop-requested
    kill_candidate
    start_system || fail system-restart-failed
    write_state restored stop-requested
    echo 'result=restored'
    exit 0
    ;;
  *) fail invalid-action ;;
esac

# A restart is the same bring-up with the state a running hijack leaves behind already in place: the
# head unit's own service is stopped, a candidate is holding the socket, and a watcher is asleep
# above it. From the first step that is not true any more, the two are the same operation -- which is
# why they share this body instead of drifting apart in two copies of the wait loops and the trap.
FORCE=0
case "$ACTION" in restart) FORCE=1 ;; esac

[ -n "$EXPECTED" ] || fail candidate-sha-missing
[ "$(hash_file "$CANDIDATE")" = "$EXPECTED" ] || fail candidate-hash-mismatch
# The watcher an earlier hijack left behind, whenever there is one.
#
# A restart always has one. A plain hijack has one in exactly one situation, and it is the situation
# this action grew a payload check for: the payload was replaced behind a running hijack, so the app no
# longer takes its own state file as the answer and runs this script again over a watcher that is still
# asleep above the old binary. It has to go before anything else is killed -- killing its candidate is
# what ends its loop, and what follows that loop is `restore_system`, which would put the head unit's
# own service back underneath whatever is started next.
# A stop left over from an earlier attempt ends the resident loop below the moment it is reached, so
# it is cleared before any branch can read it. The caller writes this file when it has run out of
# patience, and every wait that follows is what reads it -- including the loop the `taken-over`
# branch enters without passing the place this used to be cleared. Clearing it after the candidate
# had come up was the older bug: a stop asked for during the twenty-odd seconds of stopping the head
# unit's service and waiting for the socket was deleted instead of obeyed, and the script went on
# holding a socket the caller had already reported as failed.
rm -f "$STOP_FILE" 2>/dev/null || true
kill_previous_watcher
if [ "$WATCHER_KILLED" -eq 1 ] || [ "$FORCE" -eq 1 ]; then
  # Whatever happens from here, the head unit's own service has to come back: from this line until the
  # new candidate answers, the car has no working gocsdk.
  CHANGED=1
fi
# The head unit's own binary is already the candidate: the permanent install is in place, and there is
# nothing to swap. A restart may have just killed the process that was standing in for it, so the
# service is put back first -- answering `permanent` over a stopped service is the one thing this
# branch must not do.
if [ "$(hash_file "$SYSTEM_GOC")" = "$EXPECTED" ]; then
  # Whatever is holding the socket from the payload directory is, by definition, not the process this
  # answer is about: it is a candidate of an earlier payload, and a session opened on it would be on
  # the code this build replaced. It goes, and the head unit's own binary is what answers afterwards.
  if has_process "$CANDIDATE"; then
    CHANGED=1
    kill_candidate
  fi
  # The service may well be down: a restart has just taken down whatever was standing in for it, and a
  # head unit someone stopped by hand looks the same from here. Either way the answer this branch gives
  # is "the patched binary is what runs", and it is only true once init is running it -- answering over
  # a stopped service leaves the app believing in a process that is not there.
  if ! has_process "$SYSTEM_GOC"; then
    start_system || fail system-restart-failed
  fi
  write_state hijacked permanent
  echo 'result=permanent'
  exit 0
fi
# A candidate already holding the socket is the state this operation aims for -- provided it is the
# candidate on disk. One left over from the payload this build replaced answers false here, and a
# restart asks for the swap itself, so it never takes this answer.
if [ "$FORCE" -eq 0 ] && has_live_candidate && has_spp_listener; then
  # The candidate is the one on disk and it holds the socket: the state the caller asked for is
  # already true, so the candidate is left alone. What is not necessarily true is that anything is
  # *guarding* it -- the watcher may be the one killed above, or it may have died on its own and
  # been replaced by nothing. `reside` puts one back. Returning here without it leaves a candidate
  # whose death nothing notices, and on this head unit that is a car with no gocsdk until a reboot.
  if [ "$WATCHER_KILLED" -eq 1 ]; then
    write_state hijacked taken-over
  else
    write_state hijacked already-running
  fi
  echo 'result=hijacked'
  reside
fi
! has_foreign_goc || fail foreign-goc-running
# A candidate left half-started from an earlier attempt, or the one a restart is replacing: take it
# down before starting ours.
if has_process "$CANDIDATE"; then
  kill_candidate
fi
write_state starting stopping-system
# Asked whatever is there, because `stop` is also what leaves init with the service disabled. Its
# refusal only matters when something is still running: a restart begins with the head unit's own
# service already stopped by the hijack it is replacing, and failing there would fail every restart.
if ! /system/bin/stop gocsdk && has_process "$SYSTEM_GOC"; then
  fail system-stop-failed
fi
CHANGED=1
attempt=0
while has_process "$SYSTEM_GOC" && [ "$attempt" -lt 12 ]; do
  attempt=$((attempt + 1))
  sleep 1
done
! has_process "$SYSTEM_GOC" || fail system-process-still-running
# A socket goes when the process holding it is reaped, and that is not the instant `kill` returns: a
# restart has just killed a candidate that was holding it, so the table is given a moment before a
# listener is called somebody else's. Whoever is left after that is a process this script did not
# start, which is the thing the check is for.
attempt=0
while has_spp_listener && [ "$attempt" -lt 5 ]; do
  attempt=$((attempt + 1))
  sleep 1
done
! has_spp_listener || fail stale-spp-listener
write_state starting launching-candidate
"$CANDIDATE" </dev/null >/dev/null 2>&1 &
attempt=0
while [ "$attempt" -lt 20 ]; do
  # The one just launched, not a leftover one still being reaped: `has_process` would accept a
  # process whose binary is already gone, and the state written below would then describe a
  # candidate that is not the one holding the socket.
  if has_live_candidate && has_spp_listener; then
    break
  fi
  attempt=$((attempt + 1))
  sleep 1
done
[ "$attempt" -lt 20 ] || fail candidate-not-ready
write_state hijacked candidate-listening
if [ "$FORCE" -eq 1 ]; then
  echo 'result=restarted'
else
  echo 'result=hijacked'
fi
reside
