package com.cloud_idaas.pam;

import com.cloud_idaas.core.exception.IDaaSUnexpectedException;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Validate the raw API key response before the generated model coerces JSON values. */
final class ApiKeyResponse {
    private static final int MAX_BODY_BYTES = 4 * 1024 * 1024;

    private ApiKeyResponse() {}

    static InputStream validatedBody(InputStream responseBody) {
        try (InputStream input = responseBody) {
            if (input == null) throw new IDaaSUnexpectedException("Invalid credential response");
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) {
                if (output.size() + read > MAX_BODY_BYTES) throw new IDaaSUnexpectedException("Credential response too large");
                output.write(buffer, 0, read);
            }
            byte[] bytes = output.toByteArray();
            InputStream validated = new ByteArrayInputStream(bytes);
            JsonObject root = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
            JsonElement content = root.get("credentialContent");
            if (content == null || !content.isJsonObject()) throw new IDaaSUnexpectedException("Invalid credential content");
            JsonObject obj = content.getAsJsonObject();
            if (!obj.has("apiKeyContent")) {
                // ObtainCredential also returns OAuth client credentials. getApiKey historically returns null for those.
                if (obj.has("oauthClientContent") && obj.get("oauthClientContent").isJsonObject()) return validated;
                throw new IDaaSUnexpectedException("Missing API key content");
            }
            JsonElement apiKeyContent = obj.get("apiKeyContent");
            if (apiKeyContent.isJsonNull()) return validated;
            if (!apiKeyContent.isJsonObject()) throw new IDaaSUnexpectedException("Invalid API key content");
            JsonElement apiKey = apiKeyContent.getAsJsonObject().get("apiKey");
            if (apiKey == null || !apiKey.isJsonPrimitive() || !apiKey.getAsJsonPrimitive().isString()
                    || apiKey.getAsString().trim().isEmpty()) throw new IDaaSUnexpectedException("Invalid API key value");
            return validated;
        } catch (IOException e) {
            throw new IDaaSUnexpectedException("Unable to read credential response");
        } catch (JsonParseException | IllegalStateException e) {
            throw new IDaaSUnexpectedException("Invalid credential response JSON");
        } catch (IDaaSUnexpectedException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IDaaSUnexpectedException("Invalid credential response");
        }
    }
}
