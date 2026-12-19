package dev.cloudeko.supervisor.process.internal;

import dev.cloudeko.supervisor.api.v1.CommandLine;
import dev.cloudeko.supervisor.api.v1.RestartPolicy;
import dev.cloudeko.supervisor.api.v1.StartProcessRequest;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One service of a {@link ServicesFile}, as the file has it: its name and the mapping of its fields.
 *
 * @param file the file
 * @param name the name of the service
 * @param fields what the file gives for the service, a mapping of each field to its value
 */
record ServiceEntry(ServicesFile file, String name, Object fields) {

  private static final Set<String> KNOWN_FIELDS = Set.of("program", "arguments", "environment");

  /**
   * @param folder the folder of the file, absolute
   * @return the request that starts the process of the service, its program found from the folder and run in it, and
   * started again each time it exits
   * @throws IllegalArgumentException naming the service and the file when a field is missing, has the wrong type, or
   * is not one of {@code program}, {@code arguments} and {@code environment}
   */
  StartProcessRequest toRequest(Path folder) {
    if (!(fields instanceof Map<?, ?> mapping)) {
      throw new IllegalArgumentException(describe() + " is not a mapping.");
    }
    mapping.keySet().stream().filter(field -> !KNOWN_FIELDS.contains(field)).findFirst().ifPresent(field -> {
      throw new IllegalArgumentException(describe() + " has field '" + field + "', which is not program, arguments "
          + "or environment.");
    });
    if (!(mapping.get("program") instanceof String program) || program.isEmpty()) {
      throw new IllegalArgumentException(describe() + (mapping.get("program") != null
          ? " has a program that is not a path."
          : " has no program."));
    }
    if (!(mapping.get("arguments") instanceof List<?> arguments) || !arguments.stream().allMatch(
        String.class::isInstance)) {
      throw new IllegalArgumentException(describe() + (mapping.get("arguments") != null
          ? " has arguments that are not a list of text."
          : " has no arguments."));
    }
    Object environment = mapping.containsKey("environment") ? mapping.get("environment") : Map.of();
    if (!(environment instanceof Map<?, ?> variables) || !variables.values().stream().allMatch(
        String.class::isInstance)) {
      throw new IllegalArgumentException(describe() + " has an environment that is not a mapping of text.");
    }
    CommandLine.Builder commandLine = CommandLine.newBuilder().setProgram(folder.resolve(program).toString())
        .setWorkingFolder(folder.toString());
    arguments.forEach(argument -> commandLine.addArguments((String) argument));
    variables.forEach((variable, value) -> commandLine.putEnvironment(String.valueOf(variable), (String) value));
    return StartProcessRequest.newBuilder().setId(name).setCommandLine(commandLine).setRestartPolicy(
        RestartPolicy.RESTART_POLICY_ALWAYS).build();
  }

  private String describe() {
    return "Service '" + name + "' of '" + file.path() + "'";
  }
}
