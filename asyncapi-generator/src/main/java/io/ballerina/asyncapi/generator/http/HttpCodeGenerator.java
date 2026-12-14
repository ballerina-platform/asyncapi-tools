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

import io.ballerina.asyncapi.core.api.AsyncApiSpec;
import io.ballerina.asyncapi.core.model.component.AsyncApiSchema;
import io.ballerina.asyncapi.generator.GeneratorException;
import io.ballerina.asyncapi.generator.http.extractor.ConnectionAuthExtractor;
import io.ballerina.asyncapi.generator.http.extractor.DispatchTestCaseExtractor;
import io.ballerina.asyncapi.generator.http.extractor.EventIdentifierExtractor;
import io.ballerina.asyncapi.generator.http.extractor.HandshakeExtractor;
import io.ballerina.asyncapi.generator.http.extractor.ObservabilityExtractor;
import io.ballerina.asyncapi.generator.http.extractor.SchemaExtractor;
import io.ballerina.asyncapi.generator.http.extractor.ServiceTypeExtractor;
import io.ballerina.asyncapi.generator.http.extractor.WebhookAuthExtractor;
import io.ballerina.asyncapi.generator.http.generator.DataTypesGenerator;
import io.ballerina.asyncapi.generator.http.generator.DispatchTestGenerator;
import io.ballerina.asyncapi.generator.http.generator.DispatcherGenerator;
import io.ballerina.asyncapi.generator.http.generator.ListenerGenerator;
import io.ballerina.asyncapi.generator.http.generator.ServiceTypesGenerator;
import io.ballerina.asyncapi.generator.http.model.ConnectionAuthConfig;
import io.ballerina.asyncapi.generator.http.model.DispatchTestCase;
import io.ballerina.asyncapi.generator.http.model.EventIdentifierConfig;
import io.ballerina.asyncapi.generator.http.model.HandshakeConfig;
import io.ballerina.asyncapi.generator.http.model.HttpServiceType;
import io.ballerina.asyncapi.generator.http.model.ObservabilityConfig;
import io.ballerina.asyncapi.generator.http.model.WebhookAuthConfig;
import io.ballerina.asyncapi.generator.http.utils.ChannelRoutes;
import io.ballerina.asyncapi.generator.http.utils.FormBodies;
import io.ballerina.asyncapi.generator.http.validator.WebhookDslValidator;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.Console;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Controls the flow of Ballerina code generation from a parsed AsyncAPI specification.
 */
public class HttpCodeGenerator {

    private static final Logger LOG = LogManager.getLogger(HttpCodeGenerator.class);
    private static final String LICENSE_HEADER =
            "// Copyright (c) " + java.time.Year.now() + ", WSO2 LLC. (http://www.wso2.com).\n"
            + "//\n"
            + "// WSO2 LLC. licenses this file to you under the Apache License,\n"
            + "// Version 2.0 (the \"License\"); you may not use this file except\n"
            + "// in compliance with the License.\n"
            + "// You may obtain a copy of the License at\n"
            + "//\n"
            + "// http://www.apache.org/licenses/LICENSE-2.0\n"
            + "//\n"
            + "// Unless required by applicable law or agreed to in writing,\n"
            + "// software distributed under the License is distributed on an\n"
            + "// \"AS IS\" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY\n"
            + "// KIND, either express or implied.  See the License for the\n"
            + "// specific language governing permissions and limitations\n"
            + "// under the License.\n\n";
    private static final String TYPES_BAL = "types.bal";
    private static final String SERVICE_TYPES_BAL = "service_types.bal";
    private static final String LISTENER_BAL = "listener.bal";
    private static final String DISPATCHER_SERVICE_BAL = "dispatcher_service.bal";
    private static final String DISPATCH_TEST_BAL = "tests/dispatch_test.bal";

    private final AsyncApiSpec asyncApiSpec;
    private final boolean includeTests;
    private String packageName;

    /**
     * Creates a generator that also writes {@code tests/dispatch_test.bal} when the spec has
     * {@code x-ballerina-auth}.
     *
     * @param asyncApiSpec the parsed spec
     */
    public HttpCodeGenerator(AsyncApiSpec asyncApiSpec) {
        this(asyncApiSpec, true);
    }

    /**
     * Creates a generator.
     *
     * @param asyncApiSpec the parsed spec
     * @param includeTests whether to write {@code tests/dispatch_test.bal}; it is only written when the
     *                     spec has {@code x-ballerina-auth}, since the tests send signed events
     */
    public HttpCodeGenerator(AsyncApiSpec asyncApiSpec, boolean includeTests) {
        this.asyncApiSpec = asyncApiSpec;
        this.includeTests = includeTests;
    }

    /**
     * Sets the trigger's package name, the {@code module} tag of its events when the definition's
     * {@code x-ballerina-observability} gives none. Without it, the name is read from a {@code Ballerina.toml} in the
     * output directory.
     *
     * @param packageName the package name, or {@code null}
     * @return this generator
     */
    public HttpCodeGenerator withPackageName(String packageName) {
        this.packageName = packageName;
        return this;
    }

    /**
     * Runs the full generation pipeline and writes Ballerina source files to {@code outputPath}.
     * Generates the four files:
     * {@code types.bal}, {@code service_types.bal}, {@code listener.bal}, and
     * {@code dispatcher_service.bal}.
     *
     * @param outputPath the directory to write generated files into
     * @throws GeneratorException if extraction or generation fails
     */
    public void generate(Path outputPath) throws GeneratorException {
        if (outputPath == null) {
            outputPath = Path.of(""); // defaults to current working directory
        }

        // Extract data from the parsed spec
        EventIdentifierExtractor identifierExtractor = new EventIdentifierExtractor(asyncApiSpec);
        EventIdentifierConfig identifierConfig = identifierExtractor.isPresent() ? identifierExtractor.extract() : null;
        ServiceTypeExtractor serviceTypeExtractor = new ServiceTypeExtractor(asyncApiSpec, identifierConfig);
        List<HttpServiceType> serviceTypes = serviceTypeExtractor.extract();
        if (ChannelRoutes.isPerChannel(serviceTypes)) {
            serviceTypes = ChannelRoutes.resolve(serviceTypes, identifierConfig);
        } else if (identifierConfig == null) {
            // Without identifiers on channels the document's is required; this reports it missing.
            identifierConfig = identifierExtractor.extract();
        }
        Optional<HandshakeConfig> handshake = new HandshakeExtractor(asyncApiSpec).extract();
        // A body handshake is answered on the single post resource, which channel resources replace.
        if (handshake.isPresent() && !handshake.get().isQuery() && ChannelRoutes.isPerChannel(serviceTypes)) {
            throw new GeneratorException("A verification handshake in the request body is not supported with "
                    + "x-ballerina-event-identifier on channels");
        }
        if (identifierConfig != null) {
            identifierConfig = identifierConfig.withHandshake(handshake.orElse(null));
        } else if (handshake.isPresent()) {
            throw new GeneratorException("A verification handshake needs the document's x-ballerina-event-identifier");
        }
        Map<String, AsyncApiSchema> schemas = new LinkedHashMap<>(new SchemaExtractor(asyncApiSpec).extract());
        schemas.putAll(serviceTypeExtractor.getInlineSchemas());
        Optional<WebhookAuthConfig> webhookAuthConfig = new WebhookAuthExtractor(asyncApiSpec).extract();
        validateWebhookDsl(webhookAuthConfig);
        if (webhookAuthConfig.isPresent() && FormBodies.usesFormParams(webhookAuthConfig.get().input())
                && !serviceTypeExtractor.isFormEncoded()) {
            throw new GeneratorException("x-ballerina-auth input uses $formParams, but the messages are not "
                    + "form-encoded; set contentType: " + FormBodies.FORM_CONTENT_TYPE + " on them");
        }
        Map<String, String> formFieldConversions =
                serviceTypeExtractor.isFormEncoded() ? serviceTypeExtractor.getFormFieldConversions() : null;
        Optional<ConnectionAuthConfig> connectionAuthConfig = new ConnectionAuthExtractor(asyncApiSpec).extract();
        ObservabilityConfig observability = new ObservabilityExtractor(asyncApiSpec).extract(
                ChannelRoutes.isPerChannel(serviceTypes),
                packageName != null ? packageName : ObservabilityExtractor.packageName(outputPath));

        // Generate Ballerina source content
        String dataTypesContent = new DataTypesGenerator(schemas, webhookAuthConfig, connectionAuthConfig)
                .generate();
        String serviceTypesContent = new ServiceTypesGenerator(serviceTypes).generate();
        String displayLabel = asyncApiSpec.getAsyncApiInfo().title();
        String listenerContent = new ListenerGenerator(serviceTypes, webhookAuthConfig, connectionAuthConfig,
                displayLabel).generate();
        String dispatcherContent =
                new DispatcherGenerator(serviceTypes, identifierConfig, webhookAuthConfig,
                        serviceTypeExtractor.isBatched())
                .withFormBodies(formFieldConversions)
                .withObservability(observability)
                .generate();

        // Write generated files to the output directory
        List<Path> filePathsToWrite = List.of(
                outputPath.resolve(TYPES_BAL),
                outputPath.resolve(SERVICE_TYPES_BAL),
                outputPath.resolve(LISTENER_BAL),
                outputPath.resolve(DISPATCHER_SERVICE_BAL));
        validateOverwriteDecisions(filePathsToWrite);

        Path writtenDataTypes = writeFile(outputPath.resolve(TYPES_BAL), LICENSE_HEADER + dataTypesContent);
        Path writtenServiceTypes =
                writeFile(outputPath.resolve(SERVICE_TYPES_BAL), LICENSE_HEADER + serviceTypesContent);
        Path writtenListener = writeFile(outputPath.resolve(LISTENER_BAL), LICENSE_HEADER + listenerContent);
        Path writtenDispatcher =
                writeFile(outputPath.resolve(DISPATCHER_SERVICE_BAL), LICENSE_HEADER + dispatcherContent);
        LOG.info("Following files were created.\n-- {}\n-- {}\n-- {}\n-- {}",
                writtenDataTypes.getFileName(), writtenServiceTypes.getFileName(),
                writtenListener.getFileName(), writtenDispatcher.getFileName());

        if (includeTests && webhookAuthConfig.isPresent()) {
            List<DispatchTestCase> testCases = new DispatchTestCaseExtractor(asyncApiSpec).extract();
            if (!testCases.isEmpty()) {
                String dispatchTestContent =
                        new DispatchTestGenerator(testCases, webhookAuthConfig.get(), identifierConfig, schemas)
                                .withFormBodies(formFieldConversions != null)
                                .withChannelRoutes(serviceTypes)
                                .generate();
                Path writtenDispatchTest = writeFile(
                        outputPath.resolve(DISPATCH_TEST_BAL), LICENSE_HEADER + dispatchTestContent);
                LOG.info("Also generated -- {}", writtenDispatchTest.getFileName());
            }
        }
    }

    private void validateWebhookDsl(Optional<WebhookAuthConfig> webhookAuthConfig) throws GeneratorException {
        if (webhookAuthConfig.isPresent()) {
            WebhookDslValidator.validate(webhookAuthConfig.get());
        }
    }

    /**
     * Writes generated content to a file at the given absolute path.
     *
     * @param filePath absolute path of the file to write
     * @param content  the Ballerina source content
     * @throws GeneratorException if the file cannot be written
     */
    private Path writeFile(Path filePath, String content) throws GeneratorException {
        try {
            if (filePath.getParent() != null) {
                Files.createDirectories(filePath.getParent());
            }
            Files.writeString(filePath, content, StandardCharsets.UTF_8);
            return filePath;
        } catch (IOException e) {
            throw new GeneratorException(String.format("Could not write to file: %s", filePath), e);
        }
    }

    private void validateOverwriteDecisions(List<Path> filePaths) throws GeneratorException {
        Console console = System.console();
        if (console == null) {
            return;
        }
        for (Path filePath : filePaths) {
            if (!Files.exists(filePath)) {
                continue;
            }
            while (true) {
                String answer = console.readLine(
                        "'%s' already exists. Overwrite? [y/n]: ",
                        filePath.getFileName());
                if ("y".equalsIgnoreCase(answer)) {
                    break;
                } else if ("n".equalsIgnoreCase(answer)) {
                    throw new GeneratorException(
                            String.format("Generation cancelled by user: '%s' already exists.", filePath));
                }
            }
        }
    }
}
