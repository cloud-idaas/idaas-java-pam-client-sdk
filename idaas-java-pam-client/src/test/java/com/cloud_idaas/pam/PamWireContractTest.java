package com.cloud_idaas.pam;

import com.aliyun.eiam_developerapi20220225.models.ObtainCloudAccountRoleAccessCredentialResponseBody;
import com.aliyun.teaopenapi.models.Config;
import com.aliyun.teaopenapi.models.GlobalParameters;
import com.cloud_idaas.core.config.UserAgentContext;
import com.cloud_idaas.core.config.HttpConfiguration;
import com.cloud_idaas.core.config.IDaaSClientConfig;
import com.cloud_idaas.core.config.IdentityAuthenticationConfiguration;
import com.cloud_idaas.core.factory.IDaaSCredentialProviderFactory;
import com.cloud_idaas.core.util.TokenAuthnMethod;
import com.cloud_idaas.core.credential.IDaaSTokenResponse;
import com.cloud_idaas.core.exception.ClientException;
import com.cloud_idaas.core.exception.IDaaSUnexpectedException;
import com.cloud_idaas.core.exception.ServerException;
import com.cloud_idaas.pam.interceptor.BearerTokenRequestInterceptor;
import com.aliyun.tea.TeaRequest;
import com.aliyun.tea.interceptor.InterceptorContext;
import com.aliyun.tea.utils.AttributeMap;
import java.net.URI;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.time.Instant;
import com.google.gson.JsonObject;
import com.cloud_idaas.core.exception.CredentialException;
import com.cloud_idaas.core.exception.ConfigException;
import com.cloud_idaas.core.exception.HttpException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class PamWireContractTest {
    @TempDir static Path tlsDirectory;
    private static PamTestTls tls;
    private HttpsServer server;
    private volatile String headerRequestId = "wire-id";

    @BeforeAll static void setUpTls() throws Exception { tls = new PamTestTls(tlsDirectory); }
    @AfterAll static void restoreTrust() { if (tls != null) tls.close(); }
    private volatile CountDownLatch delay;
    private final CountDownLatch arrived = new CountDownLatch(1);
    private volatile String body = "{}";
    private volatile int status = 200;
    private volatile String authorization;
    private volatile String fixtureHeader;
    private volatile String path;
    private volatile List<String> userAgents;
    private final AtomicInteger lookups = new AtomicInteger();

    @BeforeEach void start() throws Exception {
        server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(tls.serverContext));
        server.createContext("/", exchange -> {
            fixtureHeader = exchange.getRequestHeaders().getFirst("X-Fixture");
            authorization = exchange.getRequestHeaders().getFirst("Authorization");
            userAgents = exchange.getRequestHeaders().get("User-Agent");
            path = exchange.getRequestURI().toASCIIString();
            arrived.countDown();
            CountDownLatch hold = delay;
            if (hold != null) {
                try { hold.await(5, TimeUnit.SECONDS); }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.getResponseHeaders().set("x-acs-request-id", headerRequestId);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    @AfterEach void stop() { server.stop(0); }

    private static String component(String name, String resource, String key) {
        Properties metadata = new Properties();
        try (java.io.InputStream in = PamWireContractTest.class.getResourceAsStream(resource)) {
            assertNotNull(in);
            metadata.load(in);
        } catch (java.io.IOException e) {
            throw new AssertionError("Cannot load the packaged version resource", e);
        }
        String value = metadata.getProperty(key);
        assertNotNull(value);
        assertTrue(value.matches("[A-Za-z0-9._+-]+"));
        return name + "/" + value;
    }

    private IDaaSPamClient client(String id) {
        return IDaaSPamClient.withOpenApiConfig(official(), "instance", () -> {
            assertTrue(UserAgentContext.currentComponents().contains(component("idaas-java-pam-client-sdk", "/com/cloud_idaas/pam/version.properties", "version")));
            lookups.incrementAndGet();
            IDaaSTokenResponse token = new IDaaSTokenResponse();
            token.setAccessToken(id);
            return token;
        });
    }

    private Config official() {
        return new Config().setUserAgent("PamCaller/2").setProtocol("https").setEndpoint("127.0.0.1:" + server.getAddress().getPort());
    }

    @Test void snapshotsValidatedOfficialGlobalParametersForThisClient() {
        Map<String, String> headers = new HashMap<>();
        Map<String, String> queries = new HashMap<>();
        headers.put("X-Fixture", "original");
        queries.put("fixtureQuery", "original");
        GlobalParameters parameters = new GlobalParameters().setHeaders(headers).setQueries(queries);
        Config transport = official().setGlobalParameters(parameters);
        IDaaSPamClient pam = IDaaSPamClient.withOpenApiConfig(transport, "instance", () -> {
            throw new AssertionError("Public validation must not fetch credentials");
        });
        headers.put("aUtHoRiZaTiOn", "fixture");
        queries.put("fixtureQuery", "changed");
        assertThrows(ConfigException.class, () -> IDaaSPamClient.withOpenApiConfig(transport, "instance", null));
        parameters.setHeaders(Collections.singletonMap("uSeR-aGeNt", "changed"));
        assertThrows(ConfigException.class, () -> IDaaSPamClient.withOpenApiConfig(transport, "instance", null));
        body = "{\"active\":true}";
        assertTrue(pam.validateAuthenticationToken("fixture"));
        assertNull(authorization);
        assertEquals("original", fixtureHeader);
        assertTrue(path.contains("fixtureQuery=original"));
        assertEquals(1, userAgents.size());
        assertTrue(userAgents.get(0).contains("PamCaller/2"));
    }

    @Test void rejectsNonHttpsTransportBeforeLookingUpCredentials() {
        for (String protocol : Arrays.asList("http", "HTTP", "ftp", " http ")) {
            ConfigException error = assertThrows(ConfigException.class, () -> IDaaSPamClient.withOpenApiConfig(
                    new Config().setEndpoint("example.invalid").setProtocol(protocol), "fixture",
                    () -> { throw new AssertionError("Unexpected token lookup"); }));
            assertTrue(error.getMessage().contains("HTTPS"));
        }
    }

    @Test void officialTimeoutIsEffectiveAndCustomTlsConfigurationsFailAtConstruction() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> IDaaSPamClient.withOpenApiConfig(official().setUserAgent("bad\r\n"), "i", () -> null));
        assertThrows(ConfigException.class, () -> IDaaSPamClient.withOpenApiConfig(official().setCa("test-ca"), "i", () -> null));
        assertThrows(ConfigException.class, () -> IDaaSPamClient.withOpenApiConfig(official().setCert("test-cert"), "i", () -> null));
        IDaaSPamClient pam = IDaaSPamClient.withOpenApiConfig(official().setConnectTimeout(1000).setReadTimeout(200), "i", () -> null);
        delay = new CountDownLatch(1);
        try {
            HttpException failure = assertThrows(HttpException.class, () -> pam.validateAuthenticationToken("fixture"));
            assertTrue(failure.getMessage().contains("timed out"), failure.getMessage());
            assertTrue(arrived.await(1, TimeUnit.SECONDS));
        } finally {
            delay.countDown();
        }
    }

    @Test void defaultClientInheritsCoreTimeout() throws Exception {
        HttpConfiguration core = new HttpConfiguration();
        core.setReadTimeout(2000);
        core.setConnectTimeout(2000);
        configure(core);
        java.util.concurrent.ExecutorService worker = java.util.concurrent.Executors.newSingleThreadExecutor();
        try (java.net.ServerSocket endpoint = new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            endpoint.setSoTimeout(3000);
            IDaaSPamClient pam = new IDaaSPamClient(endpoint.getInetAddress().getHostAddress() + ":" + endpoint.getLocalPort(),
                    "instance", () -> null);
            java.util.concurrent.Future<?> call = worker.submit(() -> pam.validateAuthenticationToken("fixture"));
            try (java.net.Socket connection = endpoint.accept()) {
                // Hold the TLS handshake open until the inherited read timeout expires.
                java.util.concurrent.ExecutionException e = assertThrows(java.util.concurrent.ExecutionException.class,
                        () -> call.get(5, TimeUnit.SECONDS));
                assertTrue(e.getCause() instanceof HttpException);
            }
        } finally {
            worker.shutdownNow();
            configure(new HttpConfiguration());
            IDaaSCredentialProviderFactory.reset();
        }
    }

    @Test void customCoreTransportRequiresExplicitPamSettingsBeforeReadingCredentials() {
        try {
            HttpConfiguration client = new HttpConfiguration();
            client.setHttpClient(request -> { throw new AssertionError("Unexpected Core network request"); });
            HttpConfiguration trust = new HttpConfiguration();
            trust.setTrustManager(org.mockito.Mockito.mock(javax.net.ssl.X509TrustManager.class));
            HttpConfiguration bypass = new HttpConfiguration();
            bypass.disableTlsVerificationForTesting();
            for (HttpConfiguration custom : Arrays.asList(client, trust, bypass)) {
                configure(custom);
                ConfigException failure = assertThrows(ConfigException.class, () -> new IDaaSPamClient("example.test", "i", null));
                assertEquals("PamTransportConfigurationRequired", failure.getErrorCode());
                assertNull(path);
                body = "{\"credentialContent\":{\"apiKeyContent\":{\"apiKey\":\"key\"}}}";
                assertEquals("key", client("bearer").getApiKey("fixture"));
                assertEquals("Bearer bearer", authorization);
                path = null;
            }
            IDaaSCredentialProviderFactory.reset();
            assertNotNull(new IDaaSPamClient("example.test", "i", () -> null));
        } finally {
            IDaaSCredentialProviderFactory.reset();
        }
    }

    @Test void preservesTokenEndpointFailuresBeforeContactingThePamService() {
        ClientException denied = new ClientException(401, "invalid_client", "Core credential request failed", "token-request");
        ServerException unavailable = new ServerException(502, "busy", "Core credential request failed", "server-request");
        for (RuntimeException failure : Arrays.asList(denied, unavailable, new CredentialException("InvalidTokenResponse", "Invalid token"))) {
            IDaaSPamClient pam = IDaaSPamClient.withOpenApiConfig(official(), "i", () -> { throw failure; });
            assertSame(failure, assertThrows(failure.getClass(), () -> pam.getApiKey("id")));
            IDaaSPamClient cached = IDaaSPamClient.withOpenApiConfig(official(), "i", () -> {
                throw new com.cloud_idaas.core.exception.CacheException(new com.cloud_idaas.core.exception.CacheException(failure));
            });
            assertSame(failure, assertThrows(failure.getClass(), () -> cached.getApiKey("id")));
        }
        assertNull(path);
    }

    @Test void eachClientUsesItsOwnCredentialAndPublicOperationsSkipTokenLookup() {
        IDaaSPamClient first = client("client-one");
        IDaaSPamClient second = client("client-two");
        assertEquals(0, lookups.get());
        body = "{\"active\":true}";
        assertTrue(first.validateAuthenticationToken("token-to-validate"));
        assertNull(authorization);
        assertEquals(0, lookups.get());
        body = "{\"credentialContent\":{\"apiKeyContent\":{\"apiKey\":\"demo\"}}}";
        assertEquals("demo", UserAgentContext.withComponents(Arrays.asList("application/1", "application/1"), () -> first.getApiKey("key")));
        assertEquals("Bearer client-one", authorization);
        assertEquals(1, userAgents.size());
        String ua = userAgents.get(0);
        String generated = com.aliyun.teautil.Common.getUserAgent(null);
        String expectedPrefix = generated.chars().allMatch(c -> c >= 32 && c <= 126) ? generated + " " : "";
        assertTrue(ua.startsWith(expectedPrefix + "PamCaller/2 idaas-java-core-sdk/"));
        assertTrue(ua.contains(component("idaas-java-core-sdk", "/com/cloud_idaas/core/sdk-version.properties", "core.version")));
        assertTrue(ua.contains(component("idaas-java-pam-client-sdk", "/com/cloud_idaas/pam/version.properties", "version")));
        assertTrue(ua.contains("application/1"));
        assertEquals(ua.indexOf("application/1"), ua.lastIndexOf("application/1"));
        assertEquals("demo", second.getApiKey("key"));
        assertEquals("Bearer client-two", authorization);
        assertEquals(2, lookups.get());
    }

    @Test void publicInterceptorSkipsPathsUsedByTheGeneratedClient() {
        IDaaSPamClient pam = client("unused");
        BearerTokenRequestInterceptor interceptor =
                new BearerTokenRequestInterceptor(() -> { throw new AssertionError("Unexpected token lookup"); });
        body = "{\"active\":true}";
        assertTrue(pam.validateAuthenticationToken("fixture"));
        String validatePath = path;
        body = "{\"jwtContent\":{\"jwtValue\":\"fixture\"}}";
        assertEquals("fixture", pam.obtainJwtAuthenticationTokenByDerivedShortToken("test-short").getJwtValue());
        assertNull(authorization);
        assertEquals(0, lookups.get());
        for (String sentPath : Arrays.asList(validatePath, path)) {
            TeaRequest request = new TeaRequest();
            request.pathname = URI.create(sentPath).getPath();
            interceptor.modifyRequest(InterceptorContext.create().setTeaRequest(request),
                    AttributeMap.empty());
        }
    }

    @Test void directStsUsesTheDeveloperApiPathAndAllThreeGeneratedCredentialShapes() {
        IDaaSPamClient pam = client("bearer");
        String[] vendors = {"alibabaCloudStsToken", "awsStsToken", "tencentCloudStsToken"};
        String[][] fields = {{"accessKeyId", "accessKeySecret", "securityToken"}, {"accessKeyId", "secretAccessKey", "sessionToken"},
                {"tmpSecretId", "tmpSecretKey", "token"}};
        for (int i = 0; i < vendors.length; i++) {
            JsonObject token = new JsonObject();
            for (String field : fields[i]) token.addProperty(field, "fixture");
            Instant tokenExpiration = Instant.now().plusSeconds(300);
            token.addProperty("expiration", tokenExpiration.toString());
            JsonObject contents = new JsonObject();
            contents.add(vendors[i], token);
            contents.addProperty("accessCredentialExpiresAt", Instant.now().plusSeconds(240).getEpochSecond());
            JsonObject document = new JsonObject();
            document.add("cloudAccountRoleAccessCredential", contents);
            document.addProperty("cloudAccountVendorType", Arrays.asList("alibaba_cloud", "aws", "tencent_cloud").get(i));
            body = document.toString();
            ObtainCloudAccountRoleAccessCredentialResponseBody credential = pam.obtainCloudAccountRoleAccessCredential("role/test", 900);
            assertTrue(path.startsWith("/v2/instance/cloudAccountRoles/_/actions/obtainAccessCredential?"));
            assertTrue(path.contains("durationSeconds=900"));
            assertTrue(path.contains("cloudAccountRoleExternalId=role%2Ftest"));
            assertEquals("Bearer bearer", authorization);
            assertNotNull(credential.getCloudAccountRoleAccessCredential());
            switch (i) {
                case 0: assertEquals("fixture", credential.getCloudAccountRoleAccessCredential().getAlibabaCloudStsToken().getSecurityToken()); break;
                case 1: assertEquals("fixture", credential.getCloudAccountRoleAccessCredential().getAwsStsToken().getSessionToken()); break;
                default: assertEquals("fixture", credential.getCloudAccountRoleAccessCredential().getTencentCloudStsToken().getToken()); break;
            }
            contents.addProperty("accessCredentialExpiresAt", tokenExpiration.getEpochSecond());
            body = document.toString();
            assertNotNull(pam.obtainCloudAccountRoleAccessCredential("role/test", null));
            contents.addProperty("accessCredentialExpiresAt", tokenExpiration.getEpochSecond() + 1);
            body = document.toString();
            assertThrows(IDaaSUnexpectedException.class, () -> pam.obtainCloudAccountRoleAccessCredential("role/test", null));
            contents.remove("accessCredentialExpiresAt");
            body = document.toString();
            assertNotNull(pam.obtainCloudAccountRoleAccessCredential("role/test", null));
            document.addProperty("cloudAccountVendorType", "different");
            body = document.toString();
            assertThrows(IDaaSUnexpectedException.class, () -> pam.obtainCloudAccountRoleAccessCredential("role/test", null));
            document.remove("cloudAccountVendorType");
            for (String field : fields[i]) {
                token.remove(field);
                body = document.toString();
                assertThrows(IDaaSUnexpectedException.class, () -> pam.obtainCloudAccountRoleAccessCredential("role/test", null));
                token.addProperty(field, 42);
                body = document.toString();
                assertThrows(IDaaSUnexpectedException.class, () -> pam.obtainCloudAccountRoleAccessCredential("role/test", null));
                token.addProperty(field, "fixture");
            }
            contents.addProperty("accessCredentialExpiresAt", 1);
            body = document.toString();
            assertThrows(IDaaSUnexpectedException.class, () -> pam.obtainCloudAccountRoleAccessCredential("role/test", null));
            contents.remove("accessCredentialExpiresAt");
            token.addProperty("expiration", "2001-01-01T00:00:00Z");
            body = document.toString();
            assertThrows(IDaaSUnexpectedException.class, () -> pam.obtainCloudAccountRoleAccessCredential("role/test", null));
        }
        for (String missing : Arrays.asList("{}", "{\"cloudAccountRoleAccessCredential\":{}}")) {
            body = missing;
            assertThrows(IDaaSUnexpectedException.class, () -> pam.obtainCloudAccountRoleAccessCredential("role/test", null));
        }
        assertThrows(IllegalArgumentException.class, () -> pam.obtainCloudAccountRoleAccessCredential("  ", 900));
    }

    private static void configure(HttpConfiguration transport) {
        IDaaSClientConfig config = new IDaaSClientConfig();
        config.setClientId("fixture");
        config.setIdaasInstanceId("fixture");
        config.setScope("example|read");
        config.setIssuer("https://example.invalid");
        config.setTokenEndpoint("https://example.invalid/token");
        IdentityAuthenticationConfiguration auth = new IdentityAuthenticationConfiguration();
        auth.setAuthnMethod(TokenAuthnMethod.CLIENT_SECRET_POST);
        auth.setClientSecretEnvVarName("TEST_SECRET");
        config.setAuthnConfiguration(auth);
        config.setHttpConfiguration(transport);
        IDaaSCredentialProviderFactory.reset();
        IDaaSCredentialProviderFactory.configure(config);
    }

    @Test void absentCoreHttpSettingsUseDefaultsForPamConstruction() {
        try {
            configure(null);
            assertNotNull(new IDaaSPamClient("example.invalid", "fixture", () -> null));
            body = "{\"active\":true}";
            assertTrue(client("unused").validateAuthenticationToken("fixture"));
            assertEquals(0, lookups.get());
        } finally {
            IDaaSCredentialProviderFactory.reset();
        }
    }

    @Test void existingClientKeepsItsIdentityWhenCoreIsReconfigured() {
        HttpConfiguration first = new HttpConfiguration();
        first.setUserAgentOverride("first/1");
        configure(first);
        try {
            IDaaSPamClient original = client("original-token");
            HttpConfiguration second = new HttpConfiguration();
            second.setUserAgentOverride("second/2");
            configure(second);
            body = "{\"credentialContent\":{\"apiKeyContent\":{\"apiKey\":\"key\"}}}";
            assertEquals("key", original.getApiKey("fixture"));
            assertEquals("Bearer original-token", authorization);
            assertEquals(Collections.singletonList("first/1"), userAgents);
            assertEquals("key", client("second-token").getApiKey("fixture"));
            assertEquals("Bearer second-token", authorization);
            assertEquals(Collections.singletonList("second/2"), userAgents);
        } finally {
            IDaaSCredentialProviderFactory.reset();
        }
    }

    @Test void explicitUserAgentReplacesTheWholeHeaderAndInvalidValuesFailEarly() {
        HttpConfiguration config = new HttpConfiguration();
        config.setUserAgentOverride("bad\r\nheader");
        assertEquals("InvalidUserAgent", assertThrows(ConfigException.class, () -> configure(config)).getErrorCode());
        config.setUserAgentOverride("CustomPam/7");
        configure(config);
        try {
            body = "{\"active\":true}";
            assertTrue(client("bearer").validateAuthenticationToken("token"));
            assertEquals(Collections.singletonList("CustomPam/7"), userAgents);
        } finally {
            configure(new HttpConfiguration());
            IDaaSCredentialProviderFactory.reset();
        }
    }

    @Test void rejectsOversizeAndCoercedApiKeysWithoutLeakingResponse() {
        IDaaSPamClient pam = client("bearer");
        for (String key : Arrays.asList("123", "\"  \"", "true")) {
            body = "{\"credentialContent\":{\"apiKeyContent\":{\"apiKey\":" + key + "}}}";
            IDaaSUnexpectedException error = assertThrows(IDaaSUnexpectedException.class, () -> pam.getApiKey("key"));
            assertFalse(error.getMessage().contains("credentialContent"));
        }
        body = "{\"credentialContent\":{\"oauthClientContent\":{\"clientId\":\"demo\"}}}";
        assertNull(pam.getApiKey("other-type"));
        body = "{\"credentialContent\":{\"apiKeyContent\":null}}";
        assertNull(pam.getApiKey("other-type"));
        for (String invalid : Arrays.asList("{}", "{\"credentialContent\":null}", "{\"credentialContent\":42}",
                "{\"credentialContent\":{}}")) {
            body = invalid;
            assertThrows(IDaaSUnexpectedException.class, () -> pam.getApiKey("key"));
        }
        body = "[\"private-response-marker\"]";
        IDaaSUnexpectedException invalid = assertThrows(IDaaSUnexpectedException.class, () -> pam.getApiKey("key"));
        assertTrue(invalid.getMessage().contains("Invalid credential response JSON"));
        assertNull(invalid.getCause());
        char[] huge = new char[4 * 1024 * 1024 + 1];
        Arrays.fill(huge, 'x');
        body = new String(huge);
        assertThrows(IDaaSUnexpectedException.class, () -> pam.getApiKey("key"));
    }

    @Test void transportFailuresCarryNoRequestOrCredentialDetail() {
        IDaaSPamClient pam = client("private-marker");
        server.stop(0);
        com.cloud_idaas.core.exception.HttpException e = assertThrows(com.cloud_idaas.core.exception.HttpException.class,
                () -> pam.getApiKey("identifier"));
        assertFalse(e.getMessage().contains("private-marker"));
        assertNull(e.getCause());
    }

    @Test void classifiesHttpErrorsAndSuppressesServiceEcho() {
        IDaaSPamClient pam = client("bearer");
        body = "{\"error\":\"denied\",\"error_description\":\"sensitive-echo\",\"request_id\":\"request-1\"}";
        status = 403;
        ClientException clientError = assertThrows(ClientException.class, () -> pam.getApiKey("key"));
        assertEquals(403, clientError.getStatusCode());
        assertEquals("denied", clientError.getErrorCode());
        assertEquals("request-1", clientError.getRequestId());
        assertFalse(clientError.getMessage().contains("sensitive-echo"));
        status = 503;
        ServerException serverError = assertThrows(ServerException.class, () -> pam.getApiKey("key"));
        assertEquals(503, serverError.getStatusCode());
        assertFalse(serverError.getMessage().contains("sensitive-echo"));
        body = "invalid JSON with sensitive-echo";
        ServerException malformed = assertThrows(ServerException.class, () -> pam.getApiKey("key"));
        assertEquals(503, malformed.getStatusCode());
        assertEquals("wire-id", malformed.getRequestId());
        for (String invalidId : Arrays.asList("Bearer private-marker", String.join("", Collections.nCopies(257, "x")))) {
            headerRequestId = invalidId;
            assertNull(assertThrows(ServerException.class, () -> pam.getApiKey("key")).getRequestId());
        }
        assertEquals("503", malformed.getErrorCode());
        assertFalse(malformed.getMessage().contains("sensitive-echo"));
    }
}
