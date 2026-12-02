## 0.0.5-beta

- The 3LO APIs introduced in the publicly released 0.0.4-beta are unavailable in 0.0.5-beta. Applications using `fetchOAuthAuthenticationTokenV2`, `getOAuthAuthorizationSession`, or `pollOAuthAuthenticationToken` should remain on 0.0.4-beta until they can migrate.
- Use Core 0.0.9-beta. Scope authentication and User-Agent composition to each PAM request.
- Validate API key response size and content and classify service errors.
- Expose cloud role STS credentials through Developer API 1.9.0.
- PAM Developer API HTTP 5xx responses now raise a Core server exception. Callers that caught `com.aliyun.tea.TeaException` for server failures should catch `com.cloud_idaas.core.exception.ServerException` and use `getStatusCode()`, `getErrorCode()` and `getRequestId()` for retry decisions and diagnostics.

0.0.3-beta:
support:
- ObtainJwtAuthenticationToken
0.0.2-beta:
support:
- GetApiKey By Token Change
- FetchOAuthAuthenticationToken
- GenerateJwtAuthenticationToken
- ObtainJwtAuthenticationTokenByDerivedShortToken
- ListAuthenticationTokens
- ValidateAuthenticationToken
- ReinstateAuthenticationToken
- ReinstateAuthenticationTokenByConsumer
- RevokeAuthenticationToken
- RevokeAuthenticationTokenByConsumer
0.0.1-beta:
support:
- GetApiKey
