
# Node.js 24 bereitstellen
FROM node:24-bookworm-slim AS node

# Docker CLI und Buildx bereitstellen
FROM docker:27-cli AS dockercli

# Offizieller Jenkins Inbound Agent mit Java 21
FROM jenkins/inbound-agent:jdk21

USER root

# Werkzeuge für Kotlin, Python und Builds
RUN apt-get update && \
    apt-get install -y --no-install-recommends \
      python3 \
      python3-venv \
      git \
      curl \
      ca-certificates \
      unzip \
      zip \
      bash \
      procps \
      build-essential && \
    rm -rf /var/lib/apt/lists/*

# Node.js 24 und npm
COPY --from=node /usr/local/ /usr/local/

# Docker CLI
COPY --from=dockercli \
    /usr/local/bin/docker \
    /usr/local/bin/docker

# Docker Buildx Plugin
COPY --from=dockercli \
    /usr/local/libexec/docker/cli-plugins/docker-buildx \
    /usr/local/libexec/docker/cli-plugins/docker-buildx

# Jenkins-Verzeichnis vorbereiten
RUN mkdir -p /home/jenkins/agent && \
    chown -R jenkins:jenkins /home/jenkins

# Nicht als root bauen
USER jenkins

WORKDIR /home/jenkins/agent
