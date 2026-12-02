package com.cloud_idaas.pam;

import com.aliyun.tea.TeaResponse;
import com.aliyun.tea.interceptor.InterceptorContext;
import com.aliyun.tea.utils.AttributeMap;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** Tea parses errors as JSON before it publishes the HTTP status. Preserve status even for non-JSON errors. */
final class PamErrorResponse {
    static final ThreadLocal<String> CURRENT_PATH = new ThreadLocal<>();
    private static final int MAX_ERROR_BYTES = 16 * 1024;

    private PamErrorResponse() {}

    static TeaResponse normalize(InterceptorContext context, AttributeMap attributes) {
        TeaResponse response = context.teaResponse();
        String path = CURRENT_PATH.get();
        if (path == null || context.teaRequest() == null || !path.equals(context.teaRequest().pathname)
                || response == null || response.statusCode < 400) return response;
        JsonObject safe = new JsonObject();
        safe.addProperty("error", String.valueOf(response.statusCode));
        if (response.headers != null) {
            for (Map.Entry<String, String> header : response.headers.entrySet()) {
                if (("x-acs-request-id".equalsIgnoreCase(header.getKey()) || "x-request-id".equalsIgnoreCase(header.getKey()))
                        && isIdentifier(header.getValue())) {
                    safe.addProperty("request_id", header.getValue());
                    if ("x-acs-request-id".equalsIgnoreCase(header.getKey())) break;
                }
            }
        }
        try (InputStream stream = response.body) {
            if (stream != null) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buffer = new byte[2048];
                int read;
                while (bytes.size() <= MAX_ERROR_BYTES && (read = stream.read(buffer)) != -1) bytes.write(buffer, 0, read);
                if (bytes.size() <= MAX_ERROR_BYTES) {
                    JsonObject body = JsonParser.parseString(new String(bytes.toByteArray(), StandardCharsets.UTF_8)).getAsJsonObject();
                    copyIdentifier(body, safe, "error", "error", "Code", "code");
                    copyIdentifier(body, safe, "request_id", "request_id", "RequestId", "requestId");
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // The known HTTP status and header request ID survive empty, malformed or truncated error bodies.
        }
        safe.addProperty("error_description", "PAM service request failed");
        response.body = new ByteArrayInputStream(safe.toString().getBytes(StandardCharsets.UTF_8));
        return response;
    }

    private static boolean isIdentifier(String value) {
        return value != null && value.length() <= 256 && value.matches("[A-Za-z0-9._:-]+");
    }

    private static void copyIdentifier(JsonObject source, JsonObject dest, String output, String... names) {
        for (String name : names) {
            JsonElement value = source.get(name);
            if (value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                    && isIdentifier(value.getAsString())) {
                dest.addProperty(output, value.getAsString());
                return;
            }
        }
    }
}
