package dev.cloudeko.supervisor.impl;

/**
 * The version of the supervisor, which the build writes into this class.
 */
final class Version {

  /**
   * The version, such as {@code 0.1.0}.
   */
  static final String VERSION = "${project.version}";

  private Version() {
  }
}
