#!/usr/bin/env bash
# S2.11 investigation helper: the throwaway stack's PostgreSQL image and the settings that matter for
# the backend crash investigation. Prints no data, only versions and settings. The container is the
# one of the stack whose log is BACKEND_LOG (its published port, perf/lib.sh), or PG_PORT; never "the
# first postgres container".
# Usage: BACKEND_LOG=perf/logs/<stack>/backend.log perf/pg-info.sh
set -uo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=perf/lib.sh
. "$HERE/lib.sh"
pg="$(pg_container_of_stack)"
[ -n "$pg" ] || { echo "no PostgreSQL container found for this stack (set BACKEND_LOG or PG_PORT)" >&2; exit 1; }
image="$(docker inspect "$pg" --format '{{.Config.Image}}')"
echo "container: $pg"
echo "image: $image"
echo "image id: $(docker inspect "$pg" --format '{{.Image}}')"
echo "repo digest: $(docker image inspect "$image" --format '{{join .RepoDigests " "}}')"
echo "command: $(docker inspect "$pg" --format '{{join .Config.Cmd " "}}')"
docker exec "$pg" psql -U test -d test -At -c "select version()" \
  -c "select 'jit=' || current_setting('jit')" \
  -c "select 'max_parallel_workers_per_gather=' || current_setting('max_parallel_workers_per_gather')" \
  -c "select 'shared_buffers=' || current_setting('shared_buffers')" \
  -c "select 'fsync=' || current_setting('fsync')" \
  -c "select 'log_error_verbosity=' || current_setting('log_error_verbosity')" \
  -c "select 'log_min_messages=' || current_setting('log_min_messages')"
