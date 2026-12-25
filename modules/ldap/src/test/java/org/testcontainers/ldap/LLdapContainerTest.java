package org.testcontainers.ldap;

import com.unboundid.ldap.sdk.BindResult;
import com.unboundid.ldap.sdk.DN;
import com.unboundid.ldap.sdk.LDAPConnection;
import com.unboundid.ldap.sdk.LDAPException;
import com.unboundid.ldap.sdk.LDAPURL;
import com.unboundid.util.ObjectPair;
import com.unboundid.util.ssl.SSLUtil;
import com.unboundid.util.ssl.TrustAllTrustManager;
import com.unboundid.util.ssl.cert.PublicKeyAlgorithmIdentifier;
import com.unboundid.util.ssl.cert.SignatureAlgorithmIdentifier;
import com.unboundid.util.ssl.cert.X509Certificate;
import org.junit.jupiter.api.Test;
import org.testcontainers.images.builder.Transferable;

import java.security.KeyPair;
import java.time.Duration;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;

class LLdapContainerTest {

    @Test
    void test() throws LDAPException {
        try ( // container {
            LLdapContainer lldap = new LLdapContainer("lldap/lldap:v0.6.1-alpine")
            // }
        ) {
            lldap.start();
            LDAPConnection connection = new LDAPConnection(lldap.getHost(), lldap.getLdapPort());
            BindResult result = connection.bind(lldap.getUser(), lldap.getPassword());
            assertThat(result).isNotNull();
        }
    }

    @Test
    void testUsingLdapUrl() throws LDAPException {
        try (LLdapContainer lldap = new LLdapContainer("lldap/lldap:v0.6.1-alpine")) {
            lldap.start();

            LDAPURL ldapUrl = new LDAPURL(lldap.getLdapUrl());
            LDAPConnection connection = new LDAPConnection(ldapUrl.getHost(), ldapUrl.getPort());
            BindResult result = connection.bind(lldap.getUser(), lldap.getPassword());
            assertThat(result).isNotNull();
        }
    }

    @Test
    void testWithCustomBaseDn() throws LDAPException {
        try (
            LLdapContainer lldap = new LLdapContainer("lldap/lldap:v0.6.1-alpine")
                .withBaseDn("dc=testcontainers,dc=org")
        ) {
            lldap.start();

            assertThat(lldap.getBaseDn()).isEqualTo("dc=testcontainers,dc=org");

            LDAPURL ldapUrl = new LDAPURL(lldap.getLdapUrl());
            LDAPConnection connection = new LDAPConnection(ldapUrl.getHost(), ldapUrl.getPort());
            BindResult result = connection.bind(lldap.getUser(), lldap.getPassword());
            assertThat(result).isNotNull();
        }
    }

    @Test
    void testWithCustomUserPass() throws LDAPException {
        try (LLdapContainer lldap = new LLdapContainer("lldap/lldap:v0.6.1-alpine").withUserPass("adminPas$word")) {
            lldap.start();

            LDAPURL ldapUrl = new LDAPURL(lldap.getLdapUrl());
            LDAPConnection connection = new LDAPConnection(ldapUrl.getHost(), ldapUrl.getPort());
            BindResult result = connection.bind(lldap.getUser(), lldap.getPassword());
            assertThat(result).isNotNull();
        }
    }

    @Test
    void testWithLdaps() throws Exception {
        long now = System.currentTimeMillis();
        ObjectPair<X509Certificate, KeyPair> certificate = X509Certificate.generateSelfSignedCertificate(
            SignatureAlgorithmIdentifier.SHA_256_WITH_RSA,
            PublicKeyAlgorithmIdentifier.RSA,
            2048,
            new DN("CN=localhost"),
            now - Duration.ofDays(1).toMillis(),
            now + Duration.ofDays(1).toMillis()
        );
        String key =
            "-----BEGIN PRIVATE KEY-----\n" +
            Base64.getMimeEncoder().encodeToString(certificate.getSecond().getPrivate().getEncoded()) +
            "\n-----END PRIVATE KEY-----\n";

        try (
            LLdapContainer lldap = new LLdapContainer("lldap/lldap:v0.6.1-alpine")
                .withEnv("LLDAP_LDAPS_OPTIONS__ENABLED", "true")
                .withEnv("LLDAP_LDAPS_OPTIONS__CERT_FILE", "/tls/cert.pem")
                .withEnv("LLDAP_LDAPS_OPTIONS__KEY_FILE", "/tls/key.pem")
                .withCopyToContainer(Transferable.of(certificate.getFirst().toPEMString()), "/tls/cert.pem")
                .withCopyToContainer(Transferable.of(key), "/tls/key.pem")
        ) {
            lldap.start();

            assertThat(lldap.getLdapUrl()).startsWith("ldaps://");

            LDAPURL ldapUrl = new LDAPURL(lldap.getLdapUrl());
            SSLUtil sslUtil = new SSLUtil(new TrustAllTrustManager());
            try (
                LDAPConnection connection = new LDAPConnection(
                    sslUtil.createSSLSocketFactory(),
                    ldapUrl.getHost(),
                    ldapUrl.getPort()
                )
            ) {
                BindResult result = connection.bind(lldap.getUser(), lldap.getPassword());
                assertThat(result).isNotNull();
            }
        }
    }
}
