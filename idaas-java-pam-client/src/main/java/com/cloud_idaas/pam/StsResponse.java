package com.cloud_idaas.pam;

import com.cloud_idaas.core.exception.IDaaSUnexpectedException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;

/** Checks the public Developer API credential fields before Tea coerces them to Java strings. */
final class StsResponse {
    private StsResponse() {}

    static void validate(Object body) {
        Map<?, ?> response = object(body);
        Map<?, ?> content = object(response.get("cloudAccountRoleAccessCredential"));
        Object vendor = response.get("cloudAccountVendorType");
        Instant now = Instant.now();
        Object commonExpiry = content.get("accessCredentialExpiresAt");
        long commonDeadline = 0;
        if (commonExpiry != null) {
            if (!(commonExpiry instanceof Number)) throw invalid();
            try {
                commonDeadline = new BigDecimal(commonExpiry.toString()).longValueExact();
                if (commonDeadline <= now.getEpochSecond() || commonDeadline > Instant.MAX.getEpochSecond()) throw invalid();
            } catch (NumberFormatException | ArithmeticException e) {
                throw invalid();
            }
        }
        int matches = 0;
        if (content.get("alibabaCloudStsToken") != null) {
            if (vendor != null && !"alibaba_cloud".equals(vendor)) throw invalid();
            validateToken(content.get("alibabaCloudStsToken"), "accessKeyId", "accessKeySecret", "securityToken", now, commonDeadline);
            matches++;
        }
        if (content.get("awsStsToken") != null) {
            if (vendor != null && !"aws".equals(vendor)) throw invalid();
            validateToken(content.get("awsStsToken"), "accessKeyId", "secretAccessKey", "sessionToken", now, commonDeadline);
            matches++;
        }
        if (content.get("tencentCloudStsToken") != null) {
            if (vendor != null && !"tencent_cloud".equals(vendor)) throw invalid();
            validateToken(content.get("tencentCloudStsToken"), "tmpSecretId", "tmpSecretKey", "token", now, commonDeadline);
            matches++;
        }
        if (matches != 1) throw invalid();
    }

    private static void validateToken(Object value, String id, String secret, String token, Instant now, long commonDeadline) {
        Map<?, ?> fields = object(value);
        text(fields, id);
        text(fields, secret);
        text(fields, token);
        try {
            Instant expiration = Instant.parse(text(fields, "expiration"));
            if (!expiration.isAfter(now) || commonDeadline > expiration.getEpochSecond()) throw invalid();
        } catch (DateTimeParseException e) {
            throw invalid();
        }
    }

    private static String text(Map<?, ?> fields, String name) {
        Object value = fields.get(name);
        if (!(value instanceof String) || ((String) value).trim().isEmpty()) throw invalid();
        return (String) value;
    }

    private static Map<?, ?> object(Object value) {
        if (!(value instanceof Map)) throw invalid();
        return (Map<?, ?>) value;
    }

    private static IDaaSUnexpectedException invalid() {
        return new IDaaSUnexpectedException("Invalid cloud role credential response");
    }
}
