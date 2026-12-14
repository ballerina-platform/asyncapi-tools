/*
 *  Copyright (c) 2026, WSO2 LLC. (http://www.wso2.com).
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
package io.ballerina.asyncapi.cmd;

import io.ballerina.asyncapi.generator.CodeGenOrchestrator;
import io.ballerina.asyncapi.generator.GeneratorException;
import io.ballerina.asyncapi.generator.Protocol;
import io.ballerina.asyncapi.generator.spi.SpecToCodeOptions;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Generates Ballerina listener/service code from an HTTP AsyncAPI definition.
 */
final class HttpProtocolCommand implements ProtocolCommand {

    private static final String DISPATCH_TEST = "tests/dispatch_test.bal";

    @Override
    public Protocol protocol() {
        return Protocol.HTTP;
    }

    @Override
    public void generate(CmdOptions opts, CmdConstants.Mode mode, Resolved resolved, CmdContext ctx)
            throws GeneratorException, IOException {
        Path inputPath = Path.of(opts.getInput());
        Path outputPath = WsProtocolCommand.outputPackage(opts, ctx);
        SpecToCodeOptions options = new SpecToCodeOptions.Builder()
                .withLicenseHeader("")
                .withIncludeTestFiles(opts.isWithTests())
                .withWarnings(ctx::printSpecWarning)
                .withPackageName(packageName(outputPath))
                .build();
        try (OutputStage stage = WsProtocolCommand.openStage(outputPath, opts, ctx)) {
            CodeGenOrchestrator.specToCode(Protocol.HTTP, inputPath, stage.stagingDir(), options);
            // Dispatch tests send signed events, so a spec without x-ballerina-auth gets none.
            if (opts.isWithTests() && !Files.exists(stage.stagingDir().resolve(DISPATCH_TEST))) {
                ctx.printWarning(ErrorMessages.WARN_HTTP_TESTS_NEED_AUTH,
                        "Add an x-ballerina-auth block to the definition to get dispatch tests.");
            }
            GeneratedHeader.apply(stage.stagingDir(), resolved.license());
            if (TriggerCompilerPlugin.stage(outputPath, stage.stagingDir(), ctx)) {
                TriggerCompilerPlugin.stageOldToolEntryRemoval(outputPath, stage);
            }
            stage.commit();
        }
    }

    // The package the code goes into: the nearest directory at or above the output directory that holds a
    // Ballerina.toml (the output is the package root, or a directory under its modules directory)
    static String packageName(Path outputPath) {
        Path root = outputPath.toAbsolutePath().normalize();
        while (root != null && !Files.isRegularFile(root.resolve(TriggerCompilerPlugin.BALLERINA_TOML))) {
            root = root.getParent();
        }
        if (root == null) {
            return null;
        }
        try {
            return AsyncApiProjectUtils.readPackageName(root);
        } catch (AsyncApiCmdToolException e) {
            return null;
        }
    }
}
