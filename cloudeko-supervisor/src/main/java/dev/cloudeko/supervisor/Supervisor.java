package dev.cloudeko.supervisor;

import dev.cloudeko.supervisor.impl.SupervisorImpl;
import io.vertx.core.Deployable;
import java.nio.file.Path;

/**
 * The supervisor, served as {@code cloudeko.supervisor.v1.ProcessService} on a Unix domain socket: it runs the
 * services of its services file, and a program when a caller asks, keeps the output of each process, and reports its
 * exit.
 *
 * <h2><a id="services">Services and processes of callers</a></h2>
 *
 * <p>
 * A service is a process whose ID is its name in the services file, which {@link
 * dev.cloudeko.supervisor.process.internal.ServicesFile} describes. The supervisor starts it once it starts, and
 * starts it again each time it exits or cannot start, after a delay of 1 s that doubles to 1 min, without end. A caller
 * lists it, waits for it and tails it as any process, but cannot start, stop or remove it. The supervisor reads the
 * services file once, when it is deployed.
 *
 * <p>
 * A caller's process is one a caller started. The restart policy of its start says whether the supervisor starts it
 * again once it exits, with the same delay. A stop or a removal ends its restarts. The supervisor never stores its
 * program, so once the supervisor is deployed again, it starts no caller's process again.
 *
 * <h2><a id="folder">The data folder</a></h2>
 *
 * <p>
 * The supervisor keeps everything in its data folder, and creates what is missing:
 * <ul>
 * <li>{@code processes/<uuid>/process.pb}: the record of each process, named by a random UUID, never by its ID</li>
 * <li>{@code processes/<uuid>/journal.<first sequence>}: its journal, an entry for each line of its stdout and
 * stderr, in files of 10 MiB named by the sequence of their first entry, of which it keeps 10</li>
 * </ul>
 * A process and its output stay until a caller removes it, across restarts of the supervisor.
 *
 * <h2><a id="lifecycle">Deploying and undeploying</a></h2>
 *
 * <p>
 * Deploying the supervisor runs these steps in order, and stops at the first that fails:
 * <ol>
 * <li>It reads the services file.</li>
 * <li>It creates the data folder when it is missing.</li>
 * <li>It reads the record of each process. A process whose record says it runs ran when an earlier run of the
 * supervisor stopped without stopping it, such as in a crash: the supervisor kills what still runs of it, and keeps it
 * as {@code LOST}. A folder without a record is deleted.</li>
 * <li>It deletes a file at the path of the socket, such as the socket of a run that crashed, and opens the
 * socket.</li>
 * <li>It starts the process of each service, in the order of the file, without waiting for one to be ready before
 * the next. The process of a service that ran before goes on with its journal.</li>
 * </ol>
 * The supervisor opens its socket only once it is ready, so a caller that connects gets a supervisor that is ready.
 * Undeploying it refuses every start from then on with {@code UNAVAILABLE}, starts no process again, waits for the
 * starts that began, and stops every process that runs, each with 10 s to stop by itself: those of callers first, then
 * each service, in the reverse of the order of the file. Then it closes the socket and deletes its file. Every program that can connect to the socket can call the supervisor.
 *
 * @apiNote A program deploys the supervisor:
 *
 * <pre>{@code
 * vertx.deployVerticle(Supervisor.create(Path.of("/opt/cloudeko/services.yaml"), Path.of("/var/lib/cloudeko/supervisor"),
 *     Path.of("/var/lib/cloudeko/supervisor/supervisor.sock")));
 * }</pre>
 */
public interface Supervisor extends Deployable {

  /**
   * Creates the supervisor. Deploying it fails with:
   * <ul>
   * <li>{@link io.vertx.core.file.FileSystemException} naming the services file when it cannot be read, the data
   * folder when it cannot be created, such as when it is a file, or the record of a process when it cannot be
   * read</li>
   * <li>{@link IllegalArgumentException} naming the services file when it is not a valid services file, or a service
   * whose name is not a process ID</li>
   * <li>{@link java.net.SocketException} naming the socket when its folder is missing, when its path has more than
   * 106 bytes on Linux, or when it cannot be opened</li>
   * </ul>
   *
   * @param servicesFile the services file, {@code services.yaml}
   * @param dataDirectory the folder of the processes, which the supervisor creates when it is missing
   * @param socket the path of the Unix domain socket, in a folder that exists
   * @return the supervisor, not deployed yet
   * @throws NullPointerException when an argument is {@code null}
   */
  static Supervisor create(Path servicesFile, Path dataDirectory, Path socket) {
    return new SupervisorImpl(servicesFile, dataDirectory, socket);
  }
}
