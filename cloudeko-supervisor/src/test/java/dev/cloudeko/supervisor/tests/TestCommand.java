package dev.cloudeko.supervisor.tests;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

record TestCommand(List<String> words) {

  TestCommand(String... words) {
    this(List.of(words));
  }

  Path program() {
    return Path.of(System.getProperty("java.home"), "bin", "java");
  }

  List<String> arguments() {
    List<String> arguments = new ArrayList<>(List.of("-Xms16m", "-p", System.getProperty("jdk.module.path"), "-m",
        TestPrograms.class.getModule().getName() + "/" + TestPrograms.class.getName()));
    arguments.addAll(words);
    return arguments;
  }

  List<String> commandLine() {
    List<String> commandLine = new ArrayList<>(List.of(program().toString()));
    commandLine.addAll(arguments());
    return commandLine;
  }
}
