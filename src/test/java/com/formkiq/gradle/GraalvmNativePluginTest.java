/**
 * Copyright [2020] FormKiQ Inc. Licensed under the Apache License, Version 2.0 (the "License"); you
 * may not use this file except in compliance with the License. You may obtain a copy of the License
 * at
 *
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * <p>
 * Unless required by applicable law or agreed to in writing, software distributed under the License
 * is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express
 * or implied. See the License for the specific language governing permissions and limitations under
 * the License.
 */
package com.formkiq.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.gradle.api.Project;
import org.gradle.api.internal.project.ProjectInternal;
import org.gradle.testfixtures.ProjectBuilder;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Unit test for the 'com.formkiq.gradle.graalvm-native-plugin' plugin. */
public class GraalvmNativePluginTest {

  @TempDir
  Path temporaryDirectory;

  @Test
  void cacheReusesBinaryAfterCommentOnlyEdit() throws IOException {
    // given
    Path project = createCacheProject("source-edit");
    assertEquals(TaskOutcome.SUCCESS,
        nativeBuild(project).task(":graalvmNativeImage").getOutcome());
    String expected = nativeOutput(project);
    Path source = project.resolve("src/main/java/Example.java");
    Files.writeString(source, Files.readString(source) + "\n// A source-only edit.\n");
    Files.delete(project.resolve("build/graalvm/output/server"));

    // when
    BuildResult result = nativeBuild(project);

    // then
    assertEquals(TaskOutcome.FROM_CACHE, result.task(":graalvmNativeImage").getOutcome());
    assertEquals(expected, nativeOutput(project));
  }

  @Test
  void cacheInvalidatesForDockerfileChange() throws IOException {
    // given
    Path project = createCacheProject("dockerfile-edit");
    nativeBuild(project);
    String original = nativeOutput(project);
    Files.writeString(project.resolve("Dockerfile"), "FROM scratch\n# changed\n");

    // when
    BuildResult result = nativeBuild(project);

    // then
    assertEquals(TaskOutcome.SUCCESS, result.task(":graalvmNativeImage").getOutcome());
    assertNotEquals(original, nativeOutput(project));
  }

  @Test
  void cacheRelocatesAcrossCheckouts() throws IOException {
    // given
    Path first = createCacheProject("first-checkout");
    Path second = createCacheProject("second-checkout");
    nativeBuild(first);

    // when
    BuildResult result = nativeBuild(second);

    // then
    assertEquals(TaskOutcome.FROM_CACHE, result.task(":graalvmNativeImage").getOutcome());
    assertEquals(nativeOutput(first), nativeOutput(second));
  }

  @Test
  void cacheInvalidatesForBytecodeAndResources() throws IOException {
    // given
    Path project = createCacheProject("compiled-inputs");
    nativeBuild(project);
    String original = nativeOutput(project);
    Files.writeString(project.resolve("src/main/java/Example.java"),
        "public class Example { public static int value() { return 2; } }\n");

    // when
    BuildResult codeResult = nativeBuild(project);

    // then
    assertEquals(TaskOutcome.SUCCESS, codeResult.task(":graalvmNativeImage").getOutcome());
    String codeOutput = nativeOutput(project);
    assertNotEquals(original, codeOutput);

    // given
    Files.writeString(project.resolve("src/main/resources/native.properties"), "value=changed\n");

    // when
    BuildResult resourceResult = nativeBuild(project);

    // then
    assertEquals(TaskOutcome.SUCCESS, resourceResult.task(":graalvmNativeImage").getOutcome());
    assertNotEquals(codeOutput, nativeOutput(project));
  }

  private Path createCacheProject(final String directory) throws IOException {
    Path project = Files.createDirectories(temporaryDirectory.resolve(directory));
    Path cache = temporaryDirectory.resolve("shared-cache");
    Files.writeString(project.resolve("settings.gradle"),
        "rootProject.name = 'cache-fixture'\nbuildCache { local { directory = '"
            + cache.toString().replace("\\", "/") + "' } }\n");
    Files.createDirectories(project.resolve("src/main/java"));
    Files.createDirectories(project.resolve("src/main/resources"));
    Files.writeString(project.resolve("src/main/java/Example.java"),
        "public class Example { public static int value() { return 1; } }\n");
    Files.writeString(project.resolve("src/main/resources/native.properties"), "value=original\n");
    Files.writeString(project.resolve("Dockerfile"), "FROM scratch\n# original\n");
    Files.writeString(project.resolve("build.gradle"),
        """
            plugins {
              id 'java'
              id 'com.formkiq.gradle.graalvm-native-plugin'
            }
            nativeImage { dockerFile = file('Dockerfile').absolutePath }
            tasks.named('graalvmNativeImage') {
              // Replace only external compilation; Gradle still computes and restores the real task cache.
              actions.clear()
              def output = layout.buildDirectory.file('graalvm/output/server').get().asFile
              def dockerfile = file('Dockerfile')
              def bytecode = file('build/classes/java/main/Example.class')
              def resource = file('build/resources/main/native.properties')
              doLast {
                output.parentFile.mkdirs()
                output.text = dockerfile.text + bytecode.bytes.encodeHex().toString() + resource.text
              }
            }
            """);
    return project;
  }

  private BuildResult nativeBuild(final Path project) {
    return GradleRunner.create().withProjectDir(project.toFile()).withPluginClasspath()
        .withTestKitDir(temporaryDirectory.resolve("testkit").toFile())
        .withArguments("graalvmNativeImage", "--build-cache", "--stacktrace").build();
  }

  private String nativeOutput(final Path project) throws IOException {
    return Files.readString(project.resolve("build/graalvm/output/server"));
  }

  /** Test Registering Task. */
  @Test
  public void pluginRegistersATask() {
    // Create a test project and apply the plugin
    Project project = ProjectBuilder.builder().build();
    project.getPlugins().apply("java-gradle-plugin");
    project.getPlugins().apply("com.formkiq.gradle.graalvm-native-plugin");
    project.getExtensions().getByType(GraalvmNativeExtension.class)
        .setMainClassName("com.example.Main");
    ((ProjectInternal) project).evaluate();

    // Verify the result
    assertNotNull(project.getTasks().findByName("graalvmNativeImage"));
  }

  /** Test Registering Task with dockerFile. */
  @Test
  public void pluginRegistersATaskWithDockerfile() {
    // Create a test project and apply the plugin
    Project project = ProjectBuilder.builder().build();
    project.getPlugins().apply("java-gradle-plugin");
    project.getPlugins().apply("com.formkiq.gradle.graalvm-native-plugin");
    project.getExtensions().getByType(GraalvmNativeExtension.class).setDockerFile("Dockerfile");
    ((ProjectInternal) project).evaluate();

    // Verify the result
    assertNotNull(project.getTasks().findByName("graalvmNativeImage"));
  }
}
