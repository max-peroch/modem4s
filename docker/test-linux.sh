#!/usr/bin/env bash
# Runs modem4s's whole test suite on Linux, in Docker: the JVM, Scala Native and Scala.js builds,
# and the format checks.
#
# Builds a local image from docker/Dockerfile (this pulls ubuntu:25.10 the first time: run it only
# if you approve that), then runs the checks as root.
#
# The project is mounted read-only and copied, so nothing is written to your working tree. The sbt
# and dependency caches live in named Docker volumes, so only the first run is slow. To remove
# everything this creates:
#   docker rmi modem4s-linux
#   docker volume rm modem4s-cache modem4s-sbt modem4s-ivy
set -euo pipefail

cd "$(dirname "$0")/.."

IMAGE=modem4s-linux
SBT_VERSION=$(sed -n 's/^sbt.version *= *//p' project/build.properties)

if ! docker info >/dev/null 2>&1; then
  echo "The Docker daemon is not running." >&2
  exit 1
fi
if [ -z "$SBT_VERSION" ]; then
  echo "Could not read sbt.version from project/build.properties." >&2
  exit 1
fi

echo "== image $IMAGE (sbt $SBT_VERSION)"
docker build --quiet --tag "$IMAGE" --build-arg "SBT_VERSION=$SBT_VERSION" docker >/dev/null

VOLUMES=(
  -v modem4s-cache:/root/.cache
  -v modem4s-sbt:/root/.sbt
  -v modem4s-ivy:/root/.ivy2
)

# A copy of the project with no build output and no IDE files.
PREPARE='cp -a /src/. /work/ && cd /work && rm -rf target project/target project/project .idea .bsp'

echo "== format checks and every test"
docker run --rm -v "$PWD":/src:ro "${VOLUMES[@]}" "$IMAGE" bash -c \
  "$PREPARE && sbt -batch \"scalafmtCheckAll; scalafmtSbtCheck; testFull\""

echo "== Linux: all green"
