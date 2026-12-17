/*
 *  Copyright (c) 2026, WSO2 LLC. (http://www.wso2.com)
 *
 *  WSO2 LLC. licenses this file to you under the Apache License,
 *  Version 2.0 (the "License"); you may not use this file except
 *  in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing,
 *  software distributed under the License is distributed on an
 *  "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 *  KIND, either express or implied.  See the License for the
 *  specific language governing permissions and limitations
 *  under the License.
 */
package io.ballerina.asyncapi.generator.http;

import io.ballerina.asyncapi.generator.CodeGenOrchestrator;
import io.ballerina.asyncapi.generator.Protocol;
import io.ballerina.asyncapi.generator.spi.SpecToCodeOptions;
import org.testng.Assert;
import org.testng.SkipException;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Builds generated triggers with {@code bal build} against the native handler in the local repository, so the
 * generated observability calls are checked against the handler's real API.
 *
 * <p>Not part of the default suite: the {@code compileGeneratedSamples} Gradle task packs the handler, pushes it to
 * the local repository and runs this class, passing the {@code bal} command in the {@code bal.command} system
 * property. Without a usable {@code bal}, every case is skipped.
 */
public class GeneratedCodeCompilesTest {

    private static final String BAL_COMMAND = "bal.command";
    private static final String BAL_OFFLINE = "bal.offline";
    private static final String HANDLER_VERSION = "native.handler.version";
    private static final long BUILD_TIMEOUT_MINUTES = 10;

    @DataProvider(name = "samples")
    public Object[][] samples() {
        return new Object[][]{
                // A body handshake with a signature: rejections before the handshake check
                {"handshake_post.yaml", "slack.trigger"},
                // Composite identifiers with a free-form action, single and batched
                {"composite_free_form_action.yaml", "github.trigger"},
                {"composite_free_form_action_batched.yaml", "github.trigger"},
                // A header identifier with HubSpot v3 signature verification
                {"hubspot_v3_verification.yaml", "hubspot.trigger"},
                // A $config('observability') field beside the handler's observability settings
                {"config_named_observability.yaml", "orders.trigger"},
                // Form bodies and per-channel resources
                {"form_bodies.yaml", "twilio.trigger"},
                {"channel_identifiers.yaml", "twilio.trigger"},
                {"body_key_identifier.yaml", "wso2is.trigger"}
        };
    }

    @Test(dataProvider = "samples")
    public void testGeneratedTriggerBuilds(String specName, String packageName) throws Exception {
        String bal = balCommand();
        Path out = Files.createTempDirectory("generated-compile");
        try {
            CodeGenOrchestrator.specToCode(Protocol.HTTP, spec(specName), out,
                    new SpecToCodeOptions.Builder().withPackageName(packageName).build());
            Files.writeString(out.resolve("Ballerina.toml"), ballerinaToml(), StandardCharsets.UTF_8);

            List<String> command = new ArrayList<>(shell(bal));
            command.add("build");
            if (Boolean.getBoolean(BAL_OFFLINE)) {
                command.add("--offline");
            }
            Path log = out.resolve("bal-build.log");
            ProcessBuilder builder = new ProcessBuilder(command).directory(out.toFile()).redirectErrorStream(true)
                    .redirectOutput(log.toFile());
            // bal runs on the JDK this build uses
            builder.environment().put("JAVA_HOME", System.getProperty("java.home"));
            Process process = builder.start();
            if (!process.waitFor(BUILD_TIMEOUT_MINUTES, TimeUnit.MINUTES)) {
                process.destroyForcibly();
                Assert.fail("bal build timed out for " + specName);
            }
            Assert.assertEquals(process.exitValue(), 0,
                    "bal build failed for " + specName + ":\n" + Files.readString(log));
        } finally {
            delete(out);
        }
    }

    private static String balCommand() {
        String bal = System.getProperty(BAL_COMMAND);
        if (bal == null || bal.isBlank() || !Files.isRegularFile(Path.of(bal))) {
            throw new SkipException("bal is unavailable (set the " + BAL_COMMAND + " system property, or run the "
                    + "compileGeneratedSamples Gradle task); generated code is not compiled");
        }
        return bal;
    }

    // A .bat file is run through cmd on Windows
    private static List<String> shell(String bal) {
        if (bal.toLowerCase(Locale.ROOT).endsWith(".bat")) {
            return List.of("cmd", "/c", bal);
        }
        return List.of(bal);
    }

    private static String ballerinaToml() {
        String version = System.getProperty(HANDLER_VERSION, "1.1.0");
        return "[package]\norg = \"sample\"\nname = \"generated\"\nversion = \"0.1.0\"\n"
                + "distribution = \"2201.14.2\"\n\n"
                + "[[dependency]]\norg = \"ballerinax\"\nname = \"asyncapi.native.handler\"\n"
                + "version = \"" + version + "\"\nrepository = \"local\"\n\n"
                + "[build-options]\nobservabilityIncluded = true\n";
    }

    private static Path spec(String name) throws Exception {
        return Path.of(Objects.requireNonNull(GeneratedCodeCompilesTest.class.getClassLoader()
                .getResource("specs/" + name)).toURI());
    }

    private static void delete(Path dir) throws IOException {
        try (Stream<Path> paths = Files.walk(dir)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }
}
