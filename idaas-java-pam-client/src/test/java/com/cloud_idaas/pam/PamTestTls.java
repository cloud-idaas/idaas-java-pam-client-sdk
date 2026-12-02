package com.cloud_idaas.pam;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyStore;

/** Per-suite loopback certificate. Only the Maven test JVM trusts the generated certificate. */
final class PamTestTls implements AutoCloseable {
    private final String previousStore = System.getProperty("javax.net.ssl.trustStore");
    private final String previousType = System.getProperty("javax.net.ssl.trustStoreType");
    private final String previousPassword = System.getProperty("javax.net.ssl.trustStorePassword");
    final SSLContext serverContext;

    PamTestTls(Path directory) throws Exception {
        Path storePath = directory.resolve("loopback.jks");
        String password = "loopback-test";
        Path keytool = Paths.get(System.getProperty("java.home"), "bin", "keytool");
        Process keygen = new ProcessBuilder(keytool.toString(), "-genkeypair", "-alias", "loopback",
                "-keyalg", "RSA", "-keysize", "2048", "-validity", "2", "-dname", "CN=localhost",
                "-ext", "SAN=IP:127.0.0.1", "-keystore", storePath.toString(), "-storetype", "JKS",
                "-storepass", password, "-keypass", password, "-noprompt").inheritIO().start();
        if (keygen.waitFor() != 0) throw new IllegalStateException("Failed to generate local HTTPS certificate");
        KeyStore keyStore = KeyStore.getInstance("JKS");
        try (InputStream in = Files.newInputStream(storePath)) { keyStore.load(in, password.toCharArray()); }
        KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(keyStore, password.toCharArray());
        serverContext = SSLContext.getInstance("TLS");
        serverContext.init(keys.getKeyManagers(), null, null);
        System.setProperty("javax.net.ssl.trustStore", storePath.toString());
        System.setProperty("javax.net.ssl.trustStoreType", "JKS");
        System.setProperty("javax.net.ssl.trustStorePassword", password);
    }

    @Override public void close() {
        restore("javax.net.ssl.trustStore", previousStore);
        restore("javax.net.ssl.trustStoreType", previousType);
        restore("javax.net.ssl.trustStorePassword", previousPassword);
    }

    private static void restore(String key, String value) {
        if (value == null) System.clearProperty(key);
        else System.setProperty(key, value);
    }
}
