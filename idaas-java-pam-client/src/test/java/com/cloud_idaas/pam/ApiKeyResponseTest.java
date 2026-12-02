package com.cloud_idaas.pam;

import com.cloud_idaas.core.exception.IDaaSUnexpectedException;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.*;

class ApiKeyResponseTest {
    @Test
    void classifiesResponseStreamFailureWithoutPropagatingContent() {
        InputStream stream = new InputStream() {
            @Override public int read() throws IOException { throw new IOException("private-response-marker"); }
        };
        IDaaSUnexpectedException error = assertThrows(IDaaSUnexpectedException.class, () -> ApiKeyResponse.validatedBody(stream));
        assertTrue(error.getMessage().contains("Unable to read credential response"));
        assertNull(error.getCause());
    }
}
