# Linux for modem4s's tests.
#
# modem4s reaches the modem through serial4s, whose Linux backend needs glibc 2.42 or newer (it made
# speed_t the rate itself), and Ubuntu 25.10 is the first Ubuntu to ship it: the usual JDK images
# are older. clang links the Scala Native build, and Node.js runs the Scala.js tests.
FROM ubuntu:25.10

ARG SBT_VERSION=2.0.12
ENV DEBIAN_FRONTEND=noninteractive

RUN apt-get update \
 && apt-get install -y --no-install-recommends \
      openjdk-25-jdk-headless ca-certificates curl libc6-dev git \
      clang nodejs \
 && rm -rf /var/lib/apt/lists/*

RUN curl -fsSL "https://github.com/sbt/sbt/releases/download/v${SBT_VERSION}/sbt-${SBT_VERSION}.tgz" \
  | tar -xz -C /opt

ENV PATH=/opt/sbt/bin:$PATH
WORKDIR /work
