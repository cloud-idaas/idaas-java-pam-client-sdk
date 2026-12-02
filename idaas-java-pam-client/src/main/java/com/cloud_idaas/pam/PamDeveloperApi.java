package com.cloud_idaas.pam;

import com.aliyun.eiam_developerapi20220225.Client;
import com.aliyun.teaopenapi.models.Config;
import com.aliyun.teaopenapi.models.GlobalParameters;
import com.aliyun.teaopenapi.models.OpenApiRequest;
import com.aliyun.teautil.Common;
import com.aliyun.teautil.models.RuntimeOptions;
import com.cloud_idaas.core.config.HttpConfiguration;
import com.cloud_idaas.core.config.UserAgentConfig;
import com.cloud_idaas.core.config.UserAgentContext;
import com.cloud_idaas.core.provider.IDaaSCredentialProvider;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Applies PAM headers on this client only. Tea's interceptor registry is shared by all clients. */
final class PamDeveloperApi extends Client {
    static final String COMPONENT = UserAgentConfig.component(PamDeveloperApi.class,
            "/com/cloud_idaas/pam/version.properties", "idaas-java-pam-client-sdk");
    private final IDaaSCredentialProvider credentials;
    private final HttpConfiguration config;
    private static boolean responseFilterInstalled;

    PamDeveloperApi(Config transport, GlobalParameters parameters, IDaaSCredentialProvider credentials, HttpConfiguration config) throws Exception {
        super(transport);
        // Tea copies public Config fields and gives _protocol priority over the generated operation default.
        this._protocol = "HTTPS";
        this._globalParameters = parameters;
        this.config = config;
        this.credentials = credentials;
        installResponseFilter(this);
    }

    private static synchronized void installResponseFilter(Client client) {
        // Tea keeps this registry on its base class. The single filter only handles an active PAM invocation.
        if (!responseFilterInstalled) {
            client.addResponseInterceptor(PamErrorResponse::normalize);
            responseFilterInstalled = true;
        }
    }

    @Override
    public Map<String, ?> doROARequest(String action, String version, String protocol, String method, String authType,
                                       String pathname, String bodyType, OpenApiRequest request, RuntimeOptions runtime) throws Exception {
        Map<String, String> headers = request.headers == null ? new HashMap<>() : new HashMap<>(request.headers);
        List<String> components = new ArrayList<>(UserAgentContext.currentComponents());
        components.add(COMPONENT);
        String official = UserAgentConfig.officialUserAgent(Common.getUserAgent(null), _userAgent);
        String userAgent = UserAgentConfig.compose(config, official, components);
        // The generated client merges a lowercase default key. Use that spelling even for explicit overrides.
        for (String key : new ArrayList<>(headers.keySet())) {
            if ("user-agent".equalsIgnoreCase(key)) {
                userAgent = headers.remove(key);
                UserAgentConfig.validateHeaderValue(userAgent);
            }
        }
        headers.put("user-agent", userAgent);
        if (!"ValidateAuthenticationToken".equals(action) && !"ObtainJwtAuthenticationTokenByDerivedShortToken".equals(action)
                && headers.keySet().stream().noneMatch("authorization"::equalsIgnoreCase)) {
            String token = UserAgentContext.withComponents(Collections.singletonList(COMPONENT), credentials::getBearerToken);
            if (token == null || token.trim().isEmpty()) throw new com.cloud_idaas.core.exception.CredentialException("InvalidTokenResponse", "Bearer credential is empty");
            headers.put("Authorization", "Bearer " + token);
        }
        request.headers = headers;
        String previous = PamErrorResponse.CURRENT_PATH.get();
        PamErrorResponse.CURRENT_PATH.set(pathname);
        try {
            if (!"ObtainCredential".equals(action)) {
                Map<String, ?> result = super.doROARequest(action, version, protocol, method, authType, pathname, bodyType, request, runtime);
                if ("ObtainCloudAccountRoleAccessCredential".equals(action)) StsResponse.validate(result.get("body"));
                return result;
            }
            Map<String, Object> result = new HashMap<>(super.doROARequest(action, version, protocol, method, authType, pathname,
                    "binary", request, runtime));
            try (InputStream content = ApiKeyResponse.validatedBody((InputStream) result.get("body"))) {
                result.put("body", Common.assertAsMap(Common.readAsJSON(content)));
            }
            return result;
        } finally {
            if (previous == null) PamErrorResponse.CURRENT_PATH.remove();
            else PamErrorResponse.CURRENT_PATH.set(previous);
        }
    }
}
