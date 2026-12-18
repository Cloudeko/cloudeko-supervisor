# Build the native image

The native binary builds with Mandrel 25, in the Mandrel builder image. The image has no Maven, so the command
mounts the Maven and the `~/.m2` folder of your machine.

1. Install Docker, Java 25 and Maven 3.9 or later.
2. In the folder of the project, run:

   ```sh
   maven="$(dirname "$(dirname "$(readlink -f "$(command -v mvn)")")")"
   docker run --rm --user "$(id -u):$(id -g)" -e HOME=/home/build \
     -v "$HOME/.m2:/home/build/.m2" -v "$maven:/opt/maven:ro" -v "$PWD:$PWD" -w "$PWD" \
     --entrypoint /opt/maven/bin/mvn quay.io/quarkus/ubi9-quarkus-mandrel-builder-image:25.0.5.1-Final-java25 \
     -Pnative package -DskipTests
   ```

The binary is `cloudeko-supervisor/target/cloudeko-supervisor`. It runs on Linux, on the architecture of your machine.

A binary for macOS or Windows builds only on that system. With Mandrel 25 installed as the JDK, and on Windows the
Microsoft C++ build tools that native-image needs, run in the folder of the project:

```sh
mvn -Pnative package -DskipTests
```
