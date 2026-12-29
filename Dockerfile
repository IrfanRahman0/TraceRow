# Builds the website and packs it with what it needs to run: Java, and PostgreSQL inside a library.

# 1. The page
FROM node:26-slim AS page
WORKDIR /site
COPY site/package.json site/package-lock.json ./
RUN npm ci
COPY site/ ./
RUN npm run build

# 2. The Java program
FROM eclipse-temurin:21-jdk AS program
WORKDIR /build
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
COPY src/main/ src/main/
COPY --from=page /site/dist/ site/dist/
# "sh" because a copy sent from Windows loses the mark that says mvnw is a program.
RUN sh mvnw -B -ntp -Dmaven.test.skip=true package \
    org.apache.maven.plugins:maven-dependency-plugin:3.8.1:copy-dependencies \
    -DincludeScope=runtime -DoutputDirectory=target/lib \
    -DexcludeArtifactIds=embedded-postgres-binaries-windows-amd64,embedded-postgres-binaries-darwin-amd64,embedded-postgres-binaries-linux-amd64-alpine

# 3. Only the results
FROM eclipse-temurin:21-jre
# PostgreSQL refuses to run as the administrator.
RUN useradd --create-home tracerow
WORKDIR /app
COPY --from=program /build/target/lib/ lib/
COPY --from=program /build/target/missingrow-0.1.0.jar ./
RUN chown tracerow /app
USER tracerow
ENV TRACEROW_DATABASE_FOLDER=/app/database
# Starts once and stops before serving anyone. The database, and what Java learned about its own
# classes (website.jsa), stay in the container, so a real start has less to do.
RUN java -XX:ArchiveClassesAtExit=website.jsa -Dspring.context.exit=onRefresh \
    -cp "missingrow-0.1.0.jar:lib/*" missingrow.Website
# Visitors come from outside the container, so listening to "localhost" is not enough here.
ENV SERVER_ADDRESS=0.0.0.0 PORT=8080
EXPOSE 8080
# Java starts directly, without a shell, so it hears when it should stop and closes PostgreSQL.
CMD ["java", "-XX:SharedArchiveFile=website.jsa", "-cp", "missingrow-0.1.0.jar:lib/*", "missingrow.Website"]
