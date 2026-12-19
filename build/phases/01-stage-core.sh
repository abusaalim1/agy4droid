#!/usr/bin/env bash
#
# 01-stage-core.sh - copy the pristine core out of the vendor tree.

log "[1/9] stage core copy"
if [ -f "$CORE_SRC" ]; then
    cp -f "$CORE_SRC" "$STAGED_CORE"
elif [ -f "${CORE_SRC}.tar.xz.part1" ]; then
    # Clean fork: the core archive is stored split (GitHub API blob size limit);
    # reassemble it byte-for-byte before unpacking.
    log "  reassembling split core archive: ${CORE_SRC}.tar.xz.part*"
    cat "${CORE_SRC}.tar.xz.part1" "${CORE_SRC}.tar.xz.part2" "${CORE_SRC}.tar.xz.part3" > "${CORE_SRC}.tar.xz"
    python3 -c "
import tarfile, sys
with tarfile.open(sys.argv[1], 'r:xz') as tar:
    tar.extract('language_server', path=sys.argv[2])
" "${CORE_SRC}.tar.xz" "$(dirname "$STAGED_CORE")"
    chmod +x "$STAGED_CORE"
elif [ -f "${CORE_SRC}.tar.xz" ]; then
    log "  unpacking core archive: ${CORE_SRC}.tar.xz"
    python3 -c "
import tarfile, sys
with tarfile.open(sys.argv[1], 'r:xz') as tar:
    tar.extract('language_server', path=sys.argv[2])
" "${CORE_SRC}.tar.xz" "$(dirname "$STAGED_CORE")"
    chmod +x "$STAGED_CORE"
elif [ -f "${CORE_SRC}.tar.gz" ]; then
    log "  unpacking core archive: ${CORE_SRC}.tar.gz"
    python3 -c "
import tarfile, sys
with tarfile.open(sys.argv[1], 'r:gz') as tar:
    tar.extract('language_server', path=sys.argv[2])
" "${CORE_SRC}.tar.gz" "$(dirname "$STAGED_CORE")"
    chmod +x "$STAGED_CORE"
else
    die "core binary or archive not found: $CORE_SRC"
fi
