package dev.cloudeko.supervisor.tests;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import sun.misc.Signal;

public final class TestPrograms {

  private TestPrograms() {
  }

  public static Path getJava() {
    return Path.of(System.getProperty("java.home"), "bin", "java");
  }

  public static List<String> getArguments(String... arguments) {
    Module module = TestPrograms.class.getModule();
    List<String> command = new ArrayList<>(List.of("-Xms16m", "-p", System.getProperty("jdk.module.path"), "-m",
        module.getName() + "/" + TestPrograms.class.getName()));
    command.addAll(List.of(arguments));
    return command;
  }

  public static void main(String[] arguments) throws IOException, InterruptedException {
    switch (arguments[0]) {
      case "exit" -> System.exit(Integer.parseInt(arguments[1]));
      case "print" -> {
        System.out.print(arguments[1]);
        System.err.print(arguments[2]);
      }
      case "describe" -> {
        for (int i = 1; i < arguments.length; i++) {
          System.out.println(System.getenv(arguments[i]));
        }
        System.out.println(Path.of("").toAbsolutePath());
      }
      case "long-line" -> System.out.print("x".repeat(Integer.parseInt(arguments[1])) + arguments[2]);
      case "count" -> {
        for (int i = 1; i <= Integer.parseInt(arguments[1]); i++) {
          System.out.println("line " + i);
        }
      }
      case "fill" -> {
        String line = "x".repeat(16 << 10) + "\n";
        for (int i = 0; i < Integer.parseInt(arguments[1]); i++) {
          System.out.print(line);
        }
      }
      case "count-slowly" -> {
        for (int i = 1; i <= Integer.parseInt(arguments[1]); i++) {
          System.out.println("line " + i);
          Thread.sleep(50);
        }
      }
      case "sleep" -> sleep();
      case "record-stop" -> {
        Signal.handle(new Signal("TERM"), _ -> {
          try {
            Files.writeString(Path.of(arguments[1]), arguments[2] + "\n", StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
          } catch (IOException e) {
            Runtime.getRuntime().halt(1);
          }
          Runtime.getRuntime().halt(0);
        });
        sleep();
      }
      case "ignore-term" -> {
        Signal.handle(new Signal("TERM"), _ -> System.out.println("term"));
        sleep();
      }
      case "start-child" -> {
        List<String> command = new ArrayList<>(List.of(getJava().toString()));
        command.addAll(getArguments("sleep"));
        Process child = new ProcessBuilder(command).inheritIO().start();
        Files.writeString(Path.of(arguments[1]), String.valueOf(child.pid()));
        sleep();
      }
      default -> throw new IllegalArgumentException("Program '" + arguments[0] + "' is not a test program.");
    }
  }

  private static void sleep() throws InterruptedException {
    System.out.println("started");
    Thread.sleep(Long.MAX_VALUE);
  }
}
