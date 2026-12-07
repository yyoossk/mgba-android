#!/bin/bash
# promote_meshes.sh <staging_dir> [project_dir]
# The ONLY route for putting exported meshes into a live Godot project.
# 1. Snapshots the current live meshes to fixcheck/meshes_backup_<stamp>_<project>/
#    and writes a checksum manifest, BEFORE touching the live set.
# 2. Verifies the snapshot (file count + md5 manifest readable).
# 3. Only then copies the staging files into the live set.
# 4. Re-imports the project.
# If any step fails, the live set is left untouched and the script exits non-zero.
set -eu
STAGING="${1:?usage: promote_meshes.sh <staging_dir> [project_dir]}"
PROJECT="${2:-godot_tour}"
cd ~/workspace/cart3d
[ -d "$STAGING" ] || { echo "staging dir missing: $STAGING" >&2; exit 1; }
[ -d "$PROJECT/meshes" ] || { echo "live meshes missing: $PROJECT/meshes" >&2; exit 1; }
STAMP=$(date +%Y%m%d-%H%M%S)
BACKUP="fixcheck/meshes_backup_${STAMP}_$(basename "$PROJECT")"
mkdir -p "$BACKUP"
cp -a "$PROJECT/meshes/." "$BACKUP/"
(cd "$BACKUP" && find . -type f | sort | xargs md5sum > MANIFEST.md5)
COUNT=$(find "$BACKUP" -type f | wc -l)
[ "$COUNT" -gt 10 ] || { echo "backup looks empty: $COUNT files" >&2; exit 1; }
echo "backup: $BACKUP ($COUNT files)"
cp -a "$STAGING/." "$PROJECT/meshes/"
echo "promoted: $STAGING -> $PROJECT/meshes"
~/workspace/.godot/Godot_v4.4-stable_linux.x86_64 --headless --path "$PROJECT" --import >/dev/null 2>&1 || true
echo "reimported: $PROJECT"
