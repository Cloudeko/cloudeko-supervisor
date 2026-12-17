package dev.cloudeko.supervisor.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.cloudeko.supervisor.api.v1.GetStatusRequest;
import dev.cloudeko.supervisor.api.v1.ListProcessesRequest;
import dev.cloudeko.supervisor.api.v1.Process;
import dev.cloudeko.supervisor.api.v1.ProcessServiceGrpcClient;
import dev.cloudeko.supervisor.api.v1.ProcessState;
import io.vertx.core.file.FileSystemException;
import io.vertx.grpc.common.GrpcStatus;
import java.io.IOException;
import java.net.SocketException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

class StartSupervisorTest extends SupervisorTest {

  @Test
  void createsItsDataFolder() throws TimeoutException {
    start();

    assertThat(dataDirectory.resolve("processes")).isDirectory();
  }

  @Test
  void replacesAFileLeftAtThePathOfItsSocket() throws IOException, TimeoutException {
    Files.writeString(socket, "left by a crash");

    start();

    assertThat(call(ProcessServiceGrpcClient.GetStatus, GetStatusRequest.getDefaultInstance()).status()).isEqualTo(
        GrpcStatus.OK);
  }

  @Test
  void failsWhenItsDataFolderIsAFile() throws IOException {
    Files.writeString(dataDirectory, "not a folder");

    assertThatThrownBy(this::start).isInstanceOf(FileSystemException.class)
        .hasMessageStartingWith("Data folder '" + dataDirectory + "' cannot be created: ");
  }

  @Test
  void failsWhenTheRecordOfAProcessCannotBeRead() throws IOException {
    Path processFolder = Files.createDirectories(dataDirectory.resolve("processes").resolve("broken"));
    Path record = Files.write(processFolder.resolve("process.pb"), new byte[] { (byte) 0xff, (byte) 0xff });

    assertThatThrownBy(this::start).isInstanceOf(FileSystemException.class)
        .hasMessageStartingWith("Record '" + record + "' cannot be read: ");
    assertThat(socket).doesNotExist();
  }

  @Test
  void failsWhenTheRecordOfAProcessIsEmpty() throws IOException {
    Path processFolder = Files.createDirectories(dataDirectory.resolve("processes").resolve("empty"));
    Path record = Files.write(processFolder.resolve("process.pb"), new byte[0]);

    assertThatThrownBy(this::start).isInstanceOf(FileSystemException.class)
        .hasMessage("Record '" + record + "' cannot be read: it is empty.");
  }

  @Test
  void keepsTheRecordOfAProcessWhoseNextRecordWasNotMovedOverIt() throws IOException, TimeoutException {
    TestJournal journal = writeProcess(Process.newBuilder().setId("web-1/main").setState(
        ProcessState.PROCESS_STATE_EXITED).setExitCode(0).build());
    Files.writeString(journal.folder().resolve("process.pb.next"), "torn");

    start();

    assertThat(callForMessage(ProcessServiceGrpcClient.ListProcesses, ListProcessesRequest.getDefaultInstance())
        .getProcessesList()).extracting(Process::getId).containsExactly("web-1/main");
  }

  @Test
  void failsWhenTheFolderOfItsSocketIsMissing() {
    socket = folder.resolve("missing/supervisor.sock");

    assertThatThrownBy(this::start).isInstanceOf(SocketException.class)
        .hasMessage("Socket '" + socket + "' cannot be opened: No such file or directory");
  }

  @Test
  @EnabledOnOs(OS.LINUX)
  void failsWhenThePathOfItsSocketIsTooLong() {
    socket = folder.resolve("s".repeat(110) + ".sock");

    assertThatThrownBy(this::start).isInstanceOf(SocketException.class)
        .hasMessageStartingWith("Socket '" + socket + "' cannot be opened: ");
  }
}
