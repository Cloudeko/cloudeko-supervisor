package dev.cloudeko.supervisor.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.cloudeko.supervisor.api.v1.ListProcessesRequest;
import dev.cloudeko.supervisor.api.v1.ProcessServiceGrpcClient;
import io.vertx.core.file.FileSystemException;
import java.io.IOException;
import java.nio.file.Files;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class ServicesFileTest extends SupervisorTest {

  @Test
  void startsWithNoServicesFromAnEmptyMapping() throws TimeoutException {
    start();

    assertThat(callForMessage(ProcessServiceGrpcClient.ListProcesses, ListProcessesRequest.getDefaultInstance())
        .getProcessesList()).isEmpty();
  }

  @Test
  void failsWhenTheFileIsMissing() throws IOException {
    Files.delete(servicesFile);

    assertThatThrownBy(this::start).isInstanceOf(FileSystemException.class)
        .hasMessageStartingWith("Services file '" + servicesFile + "' cannot be read: ");
    assertThat(socket).doesNotExist();
    assertThat(dataDirectory).doesNotExist();
  }

  @ParameterizedTest
  @ValueSource(strings = { "", "# no services\n" })
  void failsWhenTheFileIsEmpty(String content) throws IOException {
    Files.writeString(servicesFile, content);

    assertThatThrownBy(this::start).isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Services file '" + servicesFile + "' is empty.");
  }

  @Test
  void failsWhenTheFileIsNotYamlAndSaysWhere() throws IOException {
    Files.writeString(servicesFile, "web:\n  program: [x\n");

    assertThatThrownBy(this::start).isInstanceOf(IllegalArgumentException.class)
        .hasMessageStartingWith("Services file '" + servicesFile + "' is not valid YAML: ")
        .hasMessageContaining(", at line ");
  }

  @Test
  void keepsTheValuesOfAFileThatIsNotYamlOutOfItsMessage() throws IOException {
    Files.writeString(servicesFile, "web:\n  environment:\n    TOKEN: 'hunter2\n");

    assertThatThrownBy(this::start).isInstanceOf(IllegalArgumentException.class)
        .hasMessageStartingWith("Services file '" + servicesFile + "' is not valid YAML: ")
        .hasMessageNotContaining("hunter2");
  }

  @Test
  void failsWhenTwoServicesHaveTheSameName() throws IOException {
    Files.writeString(servicesFile, "web: {}\nweb: {}\n");

    assertThatThrownBy(this::start).isInstanceOf(IllegalArgumentException.class)
        .hasMessageStartingWith("Services file '" + servicesFile + "' is not valid YAML: ")
        .hasMessageContaining("web");
  }

  @Test
  void failsWhenTheFileIsNotAMapping() throws IOException {
    Files.writeString(servicesFile, "- web\n");

    assertThatThrownBy(this::start).isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Services file '" + servicesFile + "' is not a mapping of services.");
  }

  @Test
  void failsWhenTheNameOfAServiceIsNotAProcessIdAndOpensNoSocket() throws IOException {
    Files.writeString(servicesFile, "-web:\n  program: /bin/web\n  arguments: []\n");

    assertThatThrownBy(this::start).isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Service '-web' is not a process ID: names of 1 to 63 letters, digits, '.', '_' and '-', each "
            + "starting with a letter or a digit, joined by '/', at most 253 in all.");
    assertThat(socket).doesNotExist();
  }

  @ParameterizedTest
  @MethodSource
  void failsWhenAServiceIsWrong(String service, String problem) throws IOException {
    Files.writeString(servicesFile, service);

    assertThatThrownBy(this::start).isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Service 'web' of '" + servicesFile + "' " + problem);
    assertThat(socket).doesNotExist();
  }

  static Stream<Arguments> failsWhenAServiceIsWrong() {
    return Stream.of(
        Arguments.of("web: /bin/web\n", "is not a mapping."),
        Arguments.of("web:\n  arguments: []\n", "has no program."),
        Arguments.of("web:\n  program:\n  arguments: []\n", "has no program."),
        Arguments.of("web:\n  program: ''\n  arguments: []\n", "has a program that is not a path."),
        Arguments.of("web:\n  program: [/bin/web]\n  arguments: []\n", "has a program that is not a path."),
        Arguments.of("web:\n  program: /bin/web\n", "has no arguments."),
        Arguments.of("web:\n  program: /bin/web\n  arguments:\n", "has no arguments."),
        Arguments.of("web:\n  program: /bin/web\n  arguments: --port\n", "has arguments that are not a list of text."),
        Arguments.of("web:\n  program: /bin/web\n  arguments: [[--port]]\n",
            "has arguments that are not a list of text."),
        Arguments.of("web:\n  program: /bin/web\n  arguments: []\n  environment:\n",
            "has an environment that is not a mapping of text."),
        Arguments.of("web:\n  program: /bin/web\n  arguments: []\n  environment: PORT\n",
            "has an environment that is not a mapping of text."),
        Arguments.of("web:\n  program: /bin/web\n  arguments: []\n  environment:\n    PORT: [8080]\n",
            "has an environment that is not a mapping of text."),
        Arguments.of("web:\n  program: /bin/web\n  args: []\n",
            "has field 'args', which is not program, arguments or environment."));
  }
}
