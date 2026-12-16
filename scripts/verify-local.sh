#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

for tool in docker python3; do
  command -v "$tool" >/dev/null || { echo "Local verification requires $tool." >&2; exit 1; }
done
docker compose version >/dev/null
docker_os=$(docker info --format '{{.OperatingSystem}}')
if [[ ! -S /var/run/docker.sock ]]; then
  echo 'Local verification needs the local Docker socket at /var/run/docker.sock. On Windows, run it from WSL with Docker Desktop integration.' >&2
  exit 1
fi
testcontainers_network=()
if [[ "$docker_os" != *'Docker Desktop'* ]]; then
  testcontainers_network+=(--add-host=host.docker.internal:host-gateway)
fi

# Use the test overlay and a per-run project so existing dev services stay separate.
export COMPOSE_PROJECT_NAME="sg-wedding-prepush-$$"
export COMPOSE_FILE=compose.yaml:compose.test.yaml
export COMPOSE_DISABLE_ENV_FILE=1
export VERIFY_PLATFORM=$(docker version --format '{{.Server.Os}}/{{.Server.Arch}}')
export SG_WEDDING_TEST_UID=$(id -u) SG_WEDDING_TEST_GID=$(id -g)
cleanup() {
  if docker compose down --volumes >/dev/null 2>&1; then
    # Only these images belong to this run; keep the shared database and build caches.
    for service in api frontend; do
      image="$COMPOSE_PROJECT_NAME-$service:latest"
      if docker image inspect "$image" >/dev/null 2>&1; then
        docker image rm "$image" >/dev/null 2>&1 || echo "Could not remove $image" >&2
      fi
    done
  else
    echo "Could not clean up $COMPOSE_PROJECT_NAME" >&2
  fi
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

printf '\n== API and PostgreSQL ==\n'
# Wedding's Java integration tests invoke the Python guest CSV loader.
docker build -t sg-wedding-verify-java:local -f scripts/Dockerfile.verify scripts
docker run --rm "${testcontainers_network[@]}" \
  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal \
  -e SG_WEDDING_TEST_UID -e SG_WEDDING_TEST_GID \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -v "$PWD/scripts:/scripts:ro" \
  -v sg-wedding-verify-maven:/root/.m2 -v "$PWD/backend:/workspace" -w /workspace \
  sg-wedding-verify-java:local bash -c '
    restore_owner() { if [[ -d target ]]; then chown -R "$SG_WEDDING_TEST_UID:$SG_WEDDING_TEST_GID" target; fi; }
    trap restore_owner EXIT
    mvn -B -ntp verify
  '

printf '\n== Deployment scripts ==\n'
for script in scripts/*.sh .githooks/pre-push; do bash -n "$script"; done
PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s scripts/tests -q

printf '\n== Container builds and smoke checks ==\n'
docker compose build
bash scripts/test-containers.sh

printf '\n== Browser tests ==\n'
playwright_version=$(python3 -c 'import json; print(json.load(open("frontend/package-lock.json"))["packages"]["node_modules/@playwright/test"]["version"])')
frontend_container=$(docker compose ps -q frontend)
# Sharing the web container network lets Chromium use loopback for Secure cookies.
docker run --rm --init --ipc=host --network "container:$frontend_container" \
  --tmpfs /workspace/node_modules:exec -v sg-wedding-verify-npm:/root/.npm \
  -v "$PWD/frontend:/workspace" -w /workspace \
  -e SG_WEDDING_TEST_UID -e SG_WEDDING_TEST_GID \
  -e CI=true -e PLAYWRIGHT_BASE_URL=http://127.0.0.1:8080 \
  "mcr.microsoft.com/playwright:v${playwright_version}-noble" bash -c '
    restore_owner() {
      for report in playwright-report test-results; do
        if [[ -d "$report" ]]; then chown -R "$SG_WEDDING_TEST_UID:$SG_WEDDING_TEST_GID" "$report"; fi
      done
    }
    trap restore_owner EXIT
    npm ci && npm run test:e2e
  '

printf '\nLocal verification passed.\n'
