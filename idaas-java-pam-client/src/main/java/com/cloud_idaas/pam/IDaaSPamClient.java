package com.cloud_idaas.pam;

import com.aliyun.eiam_developerapi20220225.Client;
import com.aliyun.eiam_developerapi20220225.models.*;
import com.aliyun.tea.TeaException;
import com.aliyun.teaopenapi.models.Config;
import com.aliyun.teaopenapi.models.GlobalParameters;
import com.cloud_idaas.core.exception.ClientException;
import com.cloud_idaas.core.exception.ConfigException;
import com.cloud_idaas.core.exception.IDaaSUnexpectedException;
import com.cloud_idaas.core.exception.HttpException;
import com.aliyun.tea.TeaUnretryableException;
import java.io.IOException;
import com.cloud_idaas.core.factory.IDaaSCredentialProviderFactory;
import com.cloud_idaas.core.factory.IDaaSCredentialProviderFactory.RequestContext;
import com.cloud_idaas.core.config.UserAgentContext;
import com.cloud_idaas.core.config.HttpConfiguration;
import com.cloud_idaas.core.config.UserAgentConfig;
import com.cloud_idaas.core.exception.CredentialException;
import com.cloud_idaas.core.exception.CacheException;
import com.cloud_idaas.core.domain.constants.ErrorCode;
import com.cloud_idaas.core.exception.ServerException;
import java.util.Collections;
import com.cloud_idaas.core.provider.IDaaSCredentialProvider;
import com.cloud_idaas.pam.domain.*;
import com.cloud_idaas.pam.option.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class IDaaSPamClient {

    /**
     * IDaaS Developer API endpoint for developers.
     */
    private final String developerApiEndpoint;

    /**
     * IDaaS instance ID.
     */
    private final String idaasInstanceId;

    private final transient Client client;

    private static final Logger LOGGER = LoggerFactory.getLogger(IDaaSPamClient.class);

    public IDaaSPamClient() {
        this(null, null, null, null);
    }

    public IDaaSPamClient(String developerApiEndpoint, String idaasInstanceId, IDaaSCredentialProvider credentialProvider) {
        this(developerApiEndpoint, idaasInstanceId, credentialProvider, null);
    }

    /**
     * Uses official Developer API HTTP settings independently of the Core token transport.
     * Supply a host[:port] endpoint. For enterprise trust use a JVM trust store.
     */
    public static IDaaSPamClient withOpenApiConfig(Config transport, String instanceId, IDaaSCredentialProvider provider) {
        if (transport == null || !hasText(transport.getEndpoint()) || transport.getEndpoint().contains("://")) {
            throw new ConfigException("Set an official Developer API endpoint using host[:port]");
        }
        String protocol = transport.getProtocol();
        if (protocol != null && !protocol.isEmpty() && !"https".equalsIgnoreCase(protocol)) {
            throw new ConfigException("PAM Developer API requests require HTTPS");
        }
        String suffix = transport.getUserAgent();
        if (suffix != null && !suffix.isEmpty()) {
            UserAgentConfig.validateHeaderValue(suffix);
        }
        if (hasText(transport.getCa()) || hasText(transport.getKey()) || hasText(transport.getCert())) {
            throw new ConfigException("The official HTTP pool shares TLS settings. Configure enterprise trust in the JVM trust store.");
        }
        return new IDaaSPamClient(transport.getEndpoint(), instanceId, provider, transport);
    }

    private static GlobalParameters snapshotGlobalParameters(GlobalParameters parameters) {
        if (parameters == null) return null;
        GlobalParameters snapshot = new GlobalParameters();
        if (parameters.getHeaders() != null) {
            Map<String, String> headers = new HashMap<>(parameters.getHeaders());
            for (String name : headers.keySet()) {
                if ("authorization".equalsIgnoreCase(name) || "user-agent".equalsIgnoreCase(name)) {
                    throw new ConfigException("Configure PAM credentials with the provider and User-Agent with the SDK options");
                }
            }
            snapshot.setHeaders(headers);
        }
        if (parameters.getQueries() != null) snapshot.setQueries(new HashMap<>(parameters.getQueries()));
        return snapshot;
    }

    private static boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }

    private IDaaSPamClient(String developerApiEndpoint, String idaasInstanceId, IDaaSCredentialProvider credentialProvider, Config transport) {
        GlobalParameters parameters = snapshotGlobalParameters(transport == null ? null : transport.getGlobalParameters());
        RequestContext context = captureContext(credentialProvider == null, developerApiEndpoint == null || idaasInstanceId == null);
        this.developerApiEndpoint = getDeveloperApiEndpoint(developerApiEndpoint != null ? developerApiEndpoint : context.getDeveloperApiEndpoint());
        if (!hasText(this.developerApiEndpoint)) {
            throw new ConfigException("DeveloperApiEndpoint can not be empty");
        }
        this.idaasInstanceId = idaasInstanceId != null ? idaasInstanceId : context.getIdaasInstanceId();
        if (!hasText(this.idaasInstanceId)) {
            throw new ConfigException("IDaasInstanceId can not be empty");
        }
        HttpConfiguration core = context == null ? new HttpConfiguration() : context.getHttpConfiguration();
        if (transport == null) {
            if (core.getHttpClient() != null || core.getTrustManager() != null || core.getUnsafeIgnoreSSLCert()) {
                throw new ConfigException("PamTransportConfigurationRequired",
                        "Core HTTP or TLS settings cannot be applied to Developer API requests. Use IDaaSPamClient.withOpenApiConfig.");
            }
            transport = new Config().setEndpoint(this.developerApiEndpoint);
            if (context != null) {
                transport.setConnectTimeout(core.getConnectTimeout()).setReadTimeout(core.getReadTimeout());
            }
        }
        IDaaSCredentialProvider provider = credentialProvider != null ? credentialProvider :
                UserAgentContext.withComponents(Collections.singletonList(PamDeveloperApi.COMPONENT), context::getCredentialProvider);
        if (provider == null) {
            throw new ConfigException("CredentialProvider can not be empty");
        }
        try {
            this.client = new PamDeveloperApi(transport, parameters, provider, core);
        } catch (Exception e) {
            // The official SDK may include caller credentials and endpoints in its exception.
            throw new ConfigException("Unable to initialize the PAM Developer API client. Check the official SDK configuration.");
        }
    }

    private static RequestContext captureContext(boolean needsProvider, boolean needsIdentity) {
        if (needsProvider) {
            return UserAgentContext.withComponents(Collections.singletonList(PamDeveloperApi.COMPONENT),
                    () -> IDaaSCredentialProviderFactory.captureRequestContextWithProvider(PamClientConstants.SCOPE));
        }
        try {
            return IDaaSCredentialProviderFactory.captureRequestContext();
        } catch (ConfigException e) {
            if (!needsIdentity && ErrorCode.IDAAS_CREDENTIAL_PROVIDER_FACTORY_NOT_INIT.getCode().equals(e.getErrorCode())) return null;
            throw e;
        }
    }

    private String getDeveloperApiEndpoint(String developerApiEndpoint) {
        String realEndpoint = developerApiEndpoint;

        if (realEndpoint == null || realEndpoint.trim().isEmpty()) {
            return realEndpoint;
        }

        if (realEndpoint.startsWith("https://")) {
            realEndpoint = realEndpoint.substring(8);
        } else if (realEndpoint.startsWith("http://")) {
            realEndpoint = realEndpoint.substring(7);
        }

        return realEndpoint;
    }

    public String getApiKey(String credentialIdentifier) {
        try {
            ObtainCredentialRequest request = new ObtainCredentialRequest()
                    .setCredentialIdentifier(credentialIdentifier);
            ObtainCredentialResponse response = this.client.obtainCredential(this.idaasInstanceId, request);
            if (response.getStatusCode() == PamClientConstants.STATUS_CODE_200) {
                ObtainCredentialResponseBody responseBody = response.getBody();
                ObtainCredentialResponseBody.ObtainCredentialResponseBodyCredentialContent credentialContent = responseBody.getCredentialContent();
                if (credentialContent != null) {
                    ObtainCredentialResponseBody.ObtainCredentialResponseBodyCredentialContentApiKeyContent apiKeyContent
                            = credentialContent.getApiKeyContent();
                    if (apiKeyContent != null) {
                        String apiKey = apiKeyContent.getApiKey();
                        if (apiKey == null || apiKey.trim().isEmpty()) {
                            throw new IDaaSUnexpectedException("Invalid API key response");
                        }
                        return apiKey;
                    } else {
                        LOGGER.info("The credential retrieval operation using the CredentialIdentifier was successful; however, "
                                + "the ApiContent field returned null, suggesting that an incorrect API method may have been invoked.");
                    }
                }
                return null;
            }
            throw new IDaaSUnexpectedException("Failed to obtain credential, status code: " + response.getStatusCode());
        } catch (TeaException e){
            throw handleTeaException(e);
        } catch (IDaaSUnexpectedException e) {
            throw e;
        } catch (Exception e){
            LOGGER.error("Error occurred while obtaining credential");
            throw requestFailure(e);
        }
    }

    /** Calls the Developer API directly using the PAM Bearer credential. Duration is optional, in seconds. */
    public ObtainCloudAccountRoleAccessCredentialResponseBody obtainCloudAccountRoleAccessCredential(String roleExternalId, Integer durationSeconds) {
        if (roleExternalId == null || roleExternalId.trim().isEmpty()) throw new IllegalArgumentException("cloudAccountRoleExternalId is required");
        if (durationSeconds != null && durationSeconds <= 0) throw new IllegalArgumentException("durationSeconds must be positive");
        ObtainCloudAccountRoleAccessCredentialRequest request = new ObtainCloudAccountRoleAccessCredentialRequest()
                .setCloudAccountRoleExternalId(roleExternalId).setDurationSeconds(durationSeconds);
        try {
            ObtainCloudAccountRoleAccessCredentialResponse response = client.obtainCloudAccountRoleAccessCredential(idaasInstanceId, request);
            ObtainCloudAccountRoleAccessCredentialResponseBody body = response.getBody();
            if (response.getStatusCode() != 200 || body == null || body.getCloudAccountRoleAccessCredential() == null) {
                throw new IDaaSUnexpectedException("Invalid cloud role credential response");
            }
            return body;
        } catch (TeaException e) {
            throw handleTeaException(e);
        } catch (IDaaSUnexpectedException e) {
            throw e;
        } catch (Exception e) {
            throw requestFailure(e);
        }
    }

    public String fetchOAuthAuthenticationToken(String credentialIdentifier){
        return fetchOAuthAuthenticationToken(credentialIdentifier, null);
    }

    public String fetchOAuthAuthenticationToken(String credentialIdentifier, FetchOAuthAuthenticationOptions options) {
        try {
            FetchOAuthAuthenticationTokenRequest request = new FetchOAuthAuthenticationTokenRequest()
                    .setCredentialProviderIdentifier(credentialIdentifier);
            if (options != null){
                if (options.getScope() != null){
                    request.setScope(options.getScope());
                }
            }
            FetchOAuthAuthenticationTokenResponse response = this.client.fetchOAuthAuthenticationToken(this.idaasInstanceId, request);
            if (response.getStatusCode() == PamClientConstants.STATUS_CODE_200) {
                FetchOAuthAuthenticationTokenResponseBody responseBody = response.getBody();
                FetchOAuthAuthenticationTokenResponseBody.FetchOAuthAuthenticationTokenResponseBodyOauthAccessTokenContent oauthAccessTokenContent
                        = responseBody.getOauthAccessTokenContent();
                return oauthAccessTokenContent.getAccessTokenValue();
            }
            throw new IDaaSUnexpectedException("Failed to fetch OAuth authentication token, status code: " + response.getStatusCode());
        } catch (TeaException e){
            throw handleTeaException(e);
        } catch (IDaaSUnexpectedException e) {
            throw e;
        } catch (Exception e){
            throw requestFailure(e);
        }
    }

    public JwtTokenResponse generateJwtAuthenticationToken(String credentialProviderIdentifier, String subject, List<String> audiences) {
        return generateJwtAuthenticationToken(credentialProviderIdentifier, subject, audiences, null);
    }

    public JwtTokenResponse generateJwtAuthenticationToken(String credentialProviderIdentifier, String subject, List<String> audiences,
                                                     GenerateJwtAuthenticationOptions options) {
        try {
            GenerateJwtAuthenticationTokenRequest request = new GenerateJwtAuthenticationTokenRequest()
                    .setCredentialProviderIdentifier(credentialProviderIdentifier)
                    .setSubject(subject)
                    .setAudiences(new ArrayList<>(audiences));
            if (options != null){
                if (options.getIssuer() != null){
                    request.setIssuer(options.getIssuer());
                }
                if (options.getCustomClaims() != null){
                    request.setCustomClaims(options.getCustomClaims());
                }
                if (options.getExpiration() != null){
                    request.setExpiration(options.getExpiration());
                }
                if (options.getIncludeDerivedShortToken() != null){
                    request.setIncludeDerivedShortToken(options.getIncludeDerivedShortToken());
                }
            }
            GenerateJwtAuthenticationTokenResponse response = this.client.generateJwtAuthenticationToken(this.idaasInstanceId, request);
            if (response.getStatusCode() == PamClientConstants.STATUS_CODE_200) {
                GenerateJwtAuthenticationTokenResponseBody responseBody = response.getBody();
                GenerateJwtAuthenticationTokenResponseBody.GenerateJwtAuthenticationTokenResponseBodyJwtContent jwtAuthenticationTokenContent
                        = responseBody.getJwtContent();
                JwtContent jwtContent = new JwtContent(jwtAuthenticationTokenContent.getJwtValue(), jwtAuthenticationTokenContent.getDerivedShortToken());
                JwtTokenResponse jwtTokenResponse = new JwtTokenResponse();
                jwtTokenResponse.setAuthenticationTokenId(responseBody.getAuthenticationTokenId());
                jwtTokenResponse.setConsumerType(responseBody.getConsumerType());
                jwtTokenResponse.setConsumerId(responseBody.getConsumerId());
                jwtTokenResponse.setJwtContent(jwtContent);
                return jwtTokenResponse;
            }
            throw new IDaaSUnexpectedException("Failed to generate JWT authentication token, status code: " + response.getStatusCode());
        } catch (TeaException e){
            throw handleTeaException(e);
        } catch (IDaaSUnexpectedException e) {
            throw e;
        } catch (Exception e){
            throw requestFailure(e);
        }
    }

    public JwtContent obtainJwtAuthenticationToken(String consumerId, String authenticationTokenId){
        try {
            ObtainJwtAuthenticationTokenRequest request = new ObtainJwtAuthenticationTokenRequest()
                    .setConsumerId(consumerId)
                    .setAuthenticationTokenId(authenticationTokenId);
            ObtainJwtAuthenticationTokenResponse response = this.client.obtainJwtAuthenticationToken(this.idaasInstanceId, request);
            if (response.getStatusCode() == PamClientConstants.STATUS_CODE_200) {
                ObtainJwtAuthenticationTokenResponseBody responseBody = response.getBody();
                ObtainJwtAuthenticationTokenResponseBody.ObtainJwtAuthenticationTokenResponseBodyJwtContent jwtContent =
                        responseBody.getJwtContent();
                return new JwtContent(jwtContent.getJwtValue(), jwtContent.getDerivedShortToken());
            }
            throw new IDaaSUnexpectedException("Failed to obtain JWT authentication token, status code: " + response.getStatusCode());
        } catch (TeaException e){
            throw handleTeaException(e);
        } catch (IDaaSUnexpectedException e) {
            throw e;
        } catch (Exception e){
            throw requestFailure(e);
        }
    }

    public JwtContent obtainJwtAuthenticationTokenByDerivedShortToken(String derivedShortToken){
        try {
            ObtainJwtAuthenticationTokenByDerivedShortTokenRequest request = new ObtainJwtAuthenticationTokenByDerivedShortTokenRequest()
                    .setDerivedShortToken(derivedShortToken);
            ObtainJwtAuthenticationTokenByDerivedShortTokenResponse response =
                    this.client.obtainJwtAuthenticationTokenByDerivedShortToken(this.idaasInstanceId, request);
            if (response.getStatusCode() == PamClientConstants.STATUS_CODE_200) {
                ObtainJwtAuthenticationTokenByDerivedShortTokenResponseBody responseBody = response.getBody();
                ObtainJwtAuthenticationTokenByDerivedShortTokenResponseBody.ObtainJwtAuthenticationTokenByDerivedShortTokenResponseBodyJwtContent jwtContent =
                        responseBody.getJwtContent();
                return new JwtContent(jwtContent.getJwtValue(), jwtContent.getDerivedShortToken());
            }
            throw new IDaaSUnexpectedException("Failed to obtain JWT authentication token by derived short token, status code: " + response.getStatusCode());
        } catch (TeaException e){
            throw handleTeaException(e);
        } catch (IDaaSUnexpectedException e) {
            throw e;
        } catch (Exception e){
            throw requestFailure(e);
        }
    }

    public NextTokenPageableResponse<AuthenticationToken> listAuthenticationTokens(String consumerId, String credentialProviderIdentifier){
        return listAuthenticationTokens(consumerId, credentialProviderIdentifier, null);
    }

    public NextTokenPageableResponse<AuthenticationToken> listAuthenticationTokens(String consumerId, String credentialProviderIdentifier,
                                                                                   ListAuthenticationTokensOptions options){
        try {
            ListAuthenticationTokensRequest request = new ListAuthenticationTokensRequest()
                    .setConsumerId(consumerId)
                    .setCredentialProviderIdentifier(credentialProviderIdentifier);
            if (options != null){
                if (options.getNextToken() != null){
                    request.setNextToken(options.getNextToken());
                }
                if (options.getMaxResults() != null){
                    request.setMaxResults(options.getMaxResults());
                }
                if (options.getRevoked() != null){
                    request.setRevoked(options.getRevoked());
                }
                if (options.getExpired() != null){
                    request.setExpired(options.getExpired());
                }
            }
            ListAuthenticationTokensResponse response = this.client.listAuthenticationTokens(this.idaasInstanceId, request);
            if (response.getStatusCode() == PamClientConstants.STATUS_CODE_200) {
                ListAuthenticationTokensResponseBody responseBody = response.getBody();
                    NextTokenPageableResponse<AuthenticationToken> listAuthenticationTokens = new NextTokenPageableResponse<>();
                    listAuthenticationTokens.setTotalCount(responseBody.getTotalCount());
                    listAuthenticationTokens.setNextToken(responseBody.getNextToken());
                    listAuthenticationTokens.setMaxResults(responseBody.getMaxResults());
                    List<AuthenticationToken> authenticationTokenList = convertAuthenticationTokenList(responseBody.getEntities());
                    listAuthenticationTokens.setEntities(authenticationTokenList);
                    return listAuthenticationTokens;
            }
            throw new IDaaSUnexpectedException("Failed to list authentication tokens, status code: " + response.getStatusCode());
        } catch (TeaException e){
            throw handleTeaException(e);
        } catch (IDaaSUnexpectedException e) {
            throw e;
        } catch (Exception e){
            throw requestFailure(e);
        }
    }

    public Boolean validateAuthenticationToken(String token){
        return validateAuthenticationToken(token, null);
    }

    public Boolean validateAuthenticationToken(String token, ValidateAuthenticationTokenOptions options){
        try {
            ValidateAuthenticationTokenRequest request = new ValidateAuthenticationTokenRequest()
                    .setToken(token);
            if (options != null){
                if (options.getTokenTypeHint() != null){
                    request.setTokenTypeHint(options.getTokenTypeHint());
                }
            }
            ValidateAuthenticationTokenResponse response = this.client.validateAuthenticationToken(this.idaasInstanceId, request);
            if (response.getStatusCode() == PamClientConstants.STATUS_CODE_200) {
                ValidateAuthenticationTokenResponseBody responseBody = response.getBody();
                return responseBody.getActive();
            }
            throw new IDaaSUnexpectedException("Failed to validate authentication token, status code: " + response.getStatusCode());
        } catch (TeaException e){
            throw handleTeaException(e);
        } catch (IDaaSUnexpectedException e) {
            throw e;
        } catch (Exception e){
            throw requestFailure(e);
        }
    }

    public void reinstateAuthenticationToken(String token){
        reinstateAuthenticationToken(token, null);
    }

    public void reinstateAuthenticationToken(String token, ReinstateAuthenticationTokenOptions options){
        try {
            ReinstateAuthenticationTokenRequest request = new ReinstateAuthenticationTokenRequest()
                    .setToken(token);
            if (options != null){
                if (options.getTokenTypeHint() != null){
                    request.setTokenTypeHint(options.getTokenTypeHint());
                }
            }
            ReinstateAuthenticationTokenResponse response = this.client.reinstateAuthenticationToken(this.idaasInstanceId, request);
            if (response.getStatusCode() == PamClientConstants.STATUS_CODE_200) {
                return;
            }
            throw new IDaaSUnexpectedException("Failed to reinstate authentication token, status code: " + response.getStatusCode());
        } catch (TeaException e){
            throw handleTeaException(e);
        } catch (IDaaSUnexpectedException e) {
            throw e;
        } catch (Exception e){
            throw requestFailure(e);
        }
    }

    public void reinstateAuthenticationTokenByConsumer(String consumerId, String credentialProviderIdentifier){
        try {
            ReinstateAuthenticationTokenByConsumerRequest request = new ReinstateAuthenticationTokenByConsumerRequest()
                    .setConsumerId(consumerId)
                    .setCredentialProviderIdentifier(credentialProviderIdentifier);
            ReinstateAuthenticationTokenByConsumerResponse response = this.client.reinstateAuthenticationTokenByConsumer(this.idaasInstanceId, request);
            if (response.getStatusCode() == PamClientConstants.STATUS_CODE_200) {
                return;
            }
            throw new IDaaSUnexpectedException("Failed to reinstate authentication token by consumer, status code: " + response.getStatusCode());
        } catch (TeaException e){
            throw handleTeaException(e);
        } catch (IDaaSUnexpectedException e) {
            throw e;
        } catch (Exception e){
            throw requestFailure(e);
        }
    }

    public void revokeAuthenticationToken(String token){
        revokeAuthenticationToken(token, null);
    }

    public void revokeAuthenticationToken(String token, RevokeAuthenticationTokenOptions options){
        try {
            RevokeAuthenticationTokenRequest request = new RevokeAuthenticationTokenRequest()
                    .setToken(token);
            if (options != null){
                if (options.getTokenTypeHint() != null){
                    request.setTokenTypeHint(options.getTokenTypeHint());
                }
            }
            RevokeAuthenticationTokenResponse response = this.client.revokeAuthenticationToken(this.idaasInstanceId, request);
            if (response.getStatusCode() == PamClientConstants.STATUS_CODE_200) {
                return;
            }
            throw new IDaaSUnexpectedException("Failed to revoke authentication token, status code: " + response.getStatusCode());
        } catch (TeaException e){
            throw handleTeaException(e);
        } catch (IDaaSUnexpectedException e) {
            throw e;
        } catch (Exception e){
            throw requestFailure(e);
        }
    }

    public void revokeAuthenticationTokenByConsumer(String consumerId, String credentialProviderIdentifier){
        try {
            RevokeAuthenticationTokenByConsumerRequest request = new RevokeAuthenticationTokenByConsumerRequest()
                    .setConsumerId(consumerId)
                    .setCredentialProviderIdentifier(credentialProviderIdentifier);
            RevokeAuthenticationTokenByConsumerResponse response = this.client.revokeAuthenticationTokenByConsumer(this.idaasInstanceId, request);
            if (response.getStatusCode() == PamClientConstants.STATUS_CODE_200) {
                return;
            }
            throw new IDaaSUnexpectedException("Failed to revoke authentication token by consumer, status code: " + response.getStatusCode());
        } catch (TeaException e){
            throw handleTeaException(e);
        } catch (IDaaSUnexpectedException e) {
            throw e;
        } catch (Exception e){
            throw requestFailure(e);
        }
    }

    private RuntimeException requestFailure(Exception failure) {
        // A bearer provider may fail before the Developer API request is sent. Preserve its category and metadata.
        boolean cacheFailure = failure instanceof CacheException;
        boolean transportFailure = false;
        Throwable cause = failure;
        for (int depth = 0; cause != null && depth < 32; depth++, cause = cause.getCause()) {
            if ((cause == failure || cacheFailure) && (cause instanceof CredentialException || cause instanceof ClientException || cause instanceof ServerException)) {
                return (RuntimeException) cause;
            }
            // Return fixed diagnostic labels only: exception text may contain tokens or endpoint details.
            if (cause instanceof java.net.SocketTimeoutException) return new HttpException("PAM transport timed out");
            if (cause instanceof java.net.UnknownHostException) return new HttpException("PAM DNS resolution failed");
            if (cause instanceof javax.net.ssl.SSLException) return new HttpException("PAM TLS request failed");
            if (cause instanceof java.net.ConnectException) return new HttpException("PAM connection failed");
            if (cause instanceof IOException || cause instanceof TeaUnretryableException || cause instanceof HttpException) {
                transportFailure = true;
            }
        }
        if (transportFailure) return new HttpException("PAM transport request failed");
        if (cacheFailure) return new CacheException(((CacheException) failure).getErrorCode(), "PAM bearer credential cache failed");
        return new IDaaSUnexpectedException("PAM service request failed");
    }

    private RuntimeException handleTeaException(TeaException e) {
        Integer status = e.getStatusCode();
        int statusCode = status == null ? 0 : status;
        Map<String, Object> data = e.getData();
        Object rawCode = data == null ? null : data.get("error");
        Object rawRequestId = data == null ? null : data.get("request_id");
        String code = rawCode instanceof String ? (String) rawCode : e.getCode();
        String description = "PAM service request failed";
        String requestId = rawRequestId instanceof String ? (String) rawRequestId : null;
        if (statusCode >= 400 && statusCode < 500){
            LOGGER.error("Client Error: {}", code);
            return new ClientException(statusCode, code, description, requestId);
        } else if (statusCode >= 500) {
            LOGGER.error("PAM server request failed");
            return new com.cloud_idaas.core.exception.ServerException(statusCode, code, description, requestId);
        } else {
            LOGGER.error("PAM transport request failed");
            return requestFailure(e);
        }
    }

    private List<AuthenticationToken> convertAuthenticationTokenList(List<ListAuthenticationTokensResponseBody.ListAuthenticationTokensResponseBodyEntities> entities) {
        List<AuthenticationToken> authenticationTokenList = new ArrayList<>();
        if (entities == null) {
            return authenticationTokenList;
        }
        for (ListAuthenticationTokensResponseBody.ListAuthenticationTokensResponseBodyEntities entity : entities) {
            AuthenticationToken authenticationToken = new AuthenticationToken();
            authenticationToken.setInstanceId(entity.getInstanceId());
            authenticationToken.setAuthenticationTokenId(entity.getAuthenticationTokenId());
            authenticationToken.setCredentialProviderId(entity.getCredentialProviderId());
            authenticationToken.setCreateTime(entity.getCreateTime());
            authenticationToken.setUpdateTime(entity.getUpdateTime());
            authenticationToken.setAuthenticationTokenType(entity.getAuthenticationTokenType());
            authenticationToken.setRevoked(entity.getRevoked());
            authenticationToken.setCreatorType(entity.getCreatorType());
            authenticationToken.setCreatorId(entity.getCreatorId());
            authenticationToken.setConsumerType(entity.getConsumerType());
            authenticationToken.setConsumerId(entity.getConsumerId());
            authenticationToken.setExpirationTime(entity.getExpirationTime());
            authenticationTokenList.add(authenticationToken);
        }
        return authenticationTokenList;
    }

    public static IDaaSPamClientBuilder builder() {
        return new IDaaSPamClientBuilder();
    }

    public static final class IDaaSPamClientBuilder {
        private String developerApiEndpoint;
        private String idaasInstanceId;
        private IDaaSCredentialProvider credentialProvider;

        private IDaaSPamClientBuilder() {
        }

        public IDaaSPamClientBuilder developerApiEndpoint(String developerApiEndpoint) {
            this.developerApiEndpoint = developerApiEndpoint;
            return this;
        }

        public IDaaSPamClientBuilder idaasInstanceId(String idaasInstanceId) {
            this.idaasInstanceId = idaasInstanceId;
            return this;
        }

        public IDaaSPamClientBuilder credentialProvider(IDaaSCredentialProvider credentialProvider) {
            this.credentialProvider = credentialProvider;
            return this;
        }

        public IDaaSPamClient build() {
            return new IDaaSPamClient(this.developerApiEndpoint, this.idaasInstanceId, this.credentialProvider);
        }
    }

}
