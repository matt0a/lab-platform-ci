# Backend container image (plan M2.2). Build the jar, then the image, from the repository root:
#   (cd backend && ./mvnw -B -ntp -DskipTests package) && docker build -t labplatform-backend:local backend
# The build context is the jar alone (backend/.dockerignore). Settings and secrets come from the environment and from
# a secrets directory mounted at /run/secrets (backend/ENVIRONMENT.md): the image sets no profile and no secret.
# No HEALTHCHECK: the orchestrator probes /actuator/health/liveness and /actuator/health/readiness (stage 10).
# DockerfileTest checks these rules.

# Base image, both stages: Eclipse Temurin 21.0.13.1+2 JRE on Ubuntu 24.04 (noble), pinned by tag and digest. The
# digest was read from Docker Hub on 8 Dec 2026 (the same image index as the moving tag 21-jre-noble that day). To
# update: choose the new full-version tag, read its digest with `docker buildx imagetools inspect
# eclipse-temurin:<tag>`, change both FROM lines, rebuild and repeat the manual check in ENVIRONMENT.md.
FROM eclipse-temurin:21.0.13.1_2-jre-noble@sha256:d8c4be3c3bfbb003cf84ce7ad32dd73533cee8f21bd8a0a1f9a38eaddcdfd443 AS extract
WORKDIR /build
COPY target/lab-platform-*.jar application.jar
# Spring Boot 4.1.4's jar tools mode, as its own `help extract` describes it: --layers extracts every layer into its
# own folder under extracted/, the application as application.jar and its libraries in lib/. spring-boot-loader stays
# empty without --launcher, snapshot-dependencies without snapshot libraries. The dependencies (which change rarely)
# and the application (which changes every build) become separate image layers. (Reread for 4.1.4, plan Amendment 24:
# its extract command now also sets the extracted folders' times; the layout is unchanged.)
RUN java -Djarmode=tools -jar application.jar extract --layers --destination extracted

FROM eclipse-temurin:21.0.13.1_2-jre-noble@sha256:d8c4be3c3bfbb003cf84ce7ad32dd73533cee8f21bd8a0a1f9a38eaddcdfd443
# A system user and group of its own, no home and no login shell. The application files stay owned by root, so the
# process cannot change them; it writes only to /tmp (export temporary files).
RUN groupadd --system --gid 10001 labplatform \
    && useradd --system --uid 10001 --gid labplatform --no-create-home --home-dir /nonexistent \
        --shell /usr/sbin/nologin labplatform
WORKDIR /application
COPY --from=extract /build/extracted/dependencies/ ./
COPY --from=extract /build/extracted/spring-boot-loader/ ./
COPY --from=extract /build/extracted/snapshot-dependencies/ ./
COPY --from=extract /build/extracted/application/ ./
USER 10001:10001
EXPOSE 8080
# -XX:-CreateCoredumpOnCrash: the Java runtime's own crash handling writes no core file of the process's memory
# (privacy review of unit M2-U2a, round 2). Whoever runs the container also sets the core size limit to 0 (backend/ENVIRONMENT.md).
ENTRYPOINT ["java", "-XX:-CreateCoredumpOnCrash", "-jar", "/application/application.jar"]
