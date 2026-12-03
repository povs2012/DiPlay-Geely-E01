#!/system/bin/sh
BASE=${0%/*}
hash_file() {
  if [ -f "$1" ]; then
    output=$(busybox sha256sum "$1" 2>/dev/null) || output=$(sha256sum "$1" 2>/dev/null) || return 0
    set -- $output
    [ "$#" -gt 0 ] && echo "$1"
  fi
}
origin=
options=
while read dev point fstype opts rest; do
  if [ "$point" = "/system" ]; then
    origin="$dev"
    options="$opts"
    break
  fi
done < /proc/mounts
echo "id=$(/system/bin/id 2>/dev/null)"
echo "mount_source=$origin"
echo "mount_options=$options"
echo "service=$(/system/bin/getprop init.svc.gocsdk)"
echo "system_sha=$(hash_file "/system/bin/gocsdk")"
if [ -f "/system/bin/gocsdk.original" ]; then
  echo 'backup_exists=yes'
else
  echo 'backup_exists=no'
fi
echo "backup_sha=$(hash_file "/system/bin/gocsdk.original")"
echo "candidate_sha=$(hash_file "$BASE/gocsdk-spp-uuid128-v2")"
# Whether the candidate itself is the process running, which is the one thing the socket table cannot
# say: the reserved socket is the candidate's, but a reader of /proc/net/unix cannot name its owner.
candidate_running=no
for proc in /proc/[0-9]*; do
  exe=$(busybox readlink "$proc/exe" 2>/dev/null)
  case "$exe" in
    "$BASE/gocsdk-spp-uuid128-v2"|"$BASE/gocsdk-spp-uuid128-v2 (deleted)")
      candidate_running=yes
      break
      ;;
  esac
done
echo "candidate_running=$candidate_running"
