package org.kiwiproject.jersey.client;

import static java.util.Objects.nonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;
import static org.kiwiproject.jersey.client.util.JerseyTestHelpers.isFeatureRegisteredByClass;
import static org.kiwiproject.jersey.client.util.JerseyTestHelpers.isFeatureRegisteredByObject;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.codahale.metrics.MetricRegistry;
import com.codahale.metrics.jersey3.MetricsFeature;
import io.dropwizard.util.Duration;
import jakarta.ws.rs.core.MultivaluedHashMap;
import org.glassfish.jersey.client.ClientProperties;
import org.glassfish.jersey.logging.LoggingFeature;
import org.glassfish.jersey.media.multipart.MultiPartFeature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.kiwiproject.config.TlsContextConfiguration;
import org.kiwiproject.config.provider.FieldResolverStrategy;
import org.kiwiproject.config.provider.TlsConfigProvider;
import org.kiwiproject.jersey.client.filter.AddHeadersClientRequestFilter;
import org.kiwiproject.jersey.client.net.ssl.NoopHostnameVerifier;
import org.kiwiproject.registry.NoOpRegistryClient;
import org.kiwiproject.registry.client.RegistryClient;
import org.kiwiproject.security.SSLContextException;
import org.kiwiproject.test.junit.jupiter.ClearBoxTest;
import org.kiwiproject.test.security.CertificateTestHelpers;
import org.kiwiproject.test.security.TestKeyStores;

import javax.net.ssl.HostnameVerifier;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

@DisplayName("RegistryAwareClientBuilder")
class RegistryAwareClientBuilderTest {

    @TempDir
    static Path certDir;

    private static TestKeyStores testKeyStores;

    @BeforeAll
    static void beforeAll() {
        testKeyStores = CertificateTestHelpers.createJKSKeyAndTrustStores(certDir);
    }

    private RegistryAwareClientBuilder builder;
    private RegistryAwareClient client;
    private RegistryClient registryClient;

    @BeforeEach
    void setUp() {
        builder = new RegistryAwareClientBuilder();
        registryClient = new NoOpRegistryClient();
    }

    @AfterEach
    void tearDown() {
        if (nonNull(client)) {
            client.close();
        }
    }

    @Test
    @SuppressWarnings("resource") // build() throws, so no client is created
    void shouldRequireRegistryClient() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> builder.build())
                .withMessage("registryClient must not be null");
    }

    @Test
    void shouldSetDefaultTimeoutsIfNotConfigured() {
        client = builder.registryClient(registryClient).build();

        assertThat(client.getConfiguration().getProperties())
                .contains(
                        entry(ClientProperties.CONNECT_TIMEOUT, 5_000),
                        entry(ClientProperties.READ_TIMEOUT, 5_000)
                );
    }

    @Test
    void shouldHonorConfiguredTimeouts() {
        client = builder
                .registryClient(registryClient)
                .connectTimeout(1_000)
                .readTimeout(2_000)
                .build();

        assertThat(client.getConfiguration().getProperties())
                .contains(
                        entry(ClientProperties.CONNECT_TIMEOUT, 1_000),
                        entry(ClientProperties.READ_TIMEOUT, 2_000)
                );
    }

    @Test
    void shouldSetTimeoutsFromServiceIdentifier() {
        var serviceId = ServiceIdentifier.builder()
                .serviceName("test-service")
                .connectTimeout(Duration.seconds(2))
                .readTimeout(Duration.seconds(3))
                .build();

        client = builder
                .registryClient(registryClient)
                .timeoutsFrom(serviceId)
                .hostnameVerifier(new NoopHostnameVerifier())
                .build();

        assertThat(client.getConfiguration().getProperties())
                .contains(
                        entry(ClientProperties.CONNECT_TIMEOUT, 2_000),
                        entry(ClientProperties.READ_TIMEOUT, 3_000)
                );
    }

    @Test
    void shouldBuildWithLongValuedTimeoutsSetToMaxIntegerValue_EvenThoughThisWouldBeDumbInPractice() {
        assertThatCode(() -> client = builder
                .registryClient(registryClient)
                .connectTimeout((long) Integer.MAX_VALUE)
                .readTimeout((long) Integer.MAX_VALUE)
                .build())
                .doesNotThrowAnyException();
    }

    @Test
    void shouldThrowExceptionIfLongConnectTimeoutValuesExceedMaxIntegerValue() {
        assertThatThrownBy(() -> builder.connectTimeout(Integer.MAX_VALUE + 1L))
                .isInstanceOf(ArithmeticException.class);
    }

    @Test
    void shouldThrowExceptionIfLongReadTimeoutValuesExceedMaxIntegerValue() {
        assertThatThrownBy(() -> builder.readTimeout(Integer.MAX_VALUE + 1L))
                .isInstanceOf(ArithmeticException.class);
    }

    @Test
    void shouldSetTimeoutsFromJavaDurations() {
        var connectTimeout = java.time.Duration.ofSeconds(1);
        var readTimeout = java.time.Duration.ofSeconds(2);
        client = builder
                .registryClient(registryClient)
                .connectTimeout(connectTimeout)
                .readTimeout(readTimeout)
                .build();

        assertThat(client.getConfiguration().getProperties())
                .contains(
                        entry(ClientProperties.CONNECT_TIMEOUT, 1_000),
                        entry(ClientProperties.READ_TIMEOUT, 2_000)
                );
    }

    @Test
    void shouldAcceptGivenHostnameVerifier() {
        HostnameVerifier verifier = (hostname, session) -> true;

        client = builder.registryClient(registryClient).hostnameVerifier(verifier).build();
        assertThat(client.getHostnameVerifier()).isSameAs(verifier);
    }

    @Test
    void shouldSetNoopHostnameVerifierIfNotConfigured() {
        client = builder.registryClient(registryClient).build();

        assertThat(client.getHostnameVerifier()).isInstanceOf(NoopHostnameVerifier.class);
    }

    @Test
    void shouldSetSSLContextIfNotConfigured() {
        client = builder.registryClient(registryClient).build();

        assertThat(client.getSslContext()).isNotNull();
    }

    @Test
    void shouldAcceptGivenSSLContext() {
        var path = testKeyStores.requiredTrustStorePathAsString();
        var sslContext = TlsContextConfiguration.builder()
                .trustStorePath(path)
                .trustStorePassword(testKeyStores.trustStorePassword())
                .build()
                .toSSLContext();

        client = builder.registryClient(registryClient).sslContext(sslContext).build();

        assertThat(client.getSslContext()).isSameAs(sslContext);
    }

    @Test
    void shouldBuildContextFromTlsConfigProviderIfGiven() {
        var path = testKeyStores.requiredTrustStorePathAsString();
        var provider = TlsConfigProvider.builder()
                .trustStorePathResolverStrategy(FieldResolverStrategy.<String>builder().explicitValue(path).build())
                .trustStorePasswordResolverStrategy(FieldResolverStrategy.<String>builder()
                        .explicitValue(testKeyStores.trustStorePassword())
                        .build())
                .build();

        client = builder.registryClient(registryClient).tlsConfigProvider(provider).build();

        assertThat(client.getSslContext()).isNotNull();
    }

    @ClearBoxTest
    void shouldNotThrowException_WhenTlsConfigProvider_ThrowsExceptionConvertingToSSLContext() {
        var tlsConfig = mock(TlsContextConfiguration.class);
        when(tlsConfig.toSSLContext()).thenThrow(new SSLContextException("Error creating SSLContext"));

        var tlsConfigProvider = mock(TlsConfigProvider.class);
        when(tlsConfigProvider.canProvide()).thenReturn(true);
        when(tlsConfigProvider.getTlsContextConfiguration()).thenReturn(tlsConfig);

        assertThatCode(() -> client = builder
                .registryClient(registryClient)
                .tlsConfigProvider(tlsConfigProvider)
                .build())
                .doesNotThrowAnyException();
        verify(tlsConfig).toSSLContext();

        assertThat(client.getSslContext())
                .describedAs("Should still have a non-null, default SSLContext")
                .isNotNull();
    }

    @Test
    void shouldAcceptKeyStoreWithCharArrayPassword() {
        var keyStore = testKeyStores.keyStore();

        client = builder.registryClient(registryClient)
                .keyStore(keyStore, testKeyStores.keyStorePasswordAsArray())
                .build();

        assertThat(client.getSslContext()).isNotNull();
    }

    @Test
    void shouldAcceptKeyStoreWithStringPassword() {
        var keyStore = testKeyStores.keyStore();

        client = builder.registryClient(registryClient)
                .keyStore(keyStore, testKeyStores.keyStorePassword())
                .build();

        assertThat(client.getSslContext()).isNotNull();
    }

    @Test
    void shouldAcceptTrustStore() {
        var trustStore = testKeyStores.trustStore();

        client = builder.registryClient(registryClient).trustStore(trustStore).build();

        assertThat(client.getSslContext()).isNotNull();
    }

    @Test
    void shouldNotRetainSslContextWhenKeyStoreIsSetAfterSslContext() {
        var path = testKeyStores.requiredTrustStorePathAsString();
        var sslContext = TlsContextConfiguration.builder()
                .trustStorePath(path)
                .trustStorePassword(testKeyStores.trustStorePassword())
                .build()
                .toSSLContext();

        var keyStore = testKeyStores.keyStore();

        client = builder
                .registryClient(registryClient)
                .sslContext(sslContext)
                .keyStore(keyStore, testKeyStores.keyStorePasswordAsArray())
                .build();

        assertThat(client.getSslContext()).isNotSameAs(sslContext);
    }

    @Test
    void shouldNotRetainSslContextWhenTrustStoreIsSetAfterSslContext() {
        var path = testKeyStores.requiredTrustStorePathAsString();
        var sslContext = TlsContextConfiguration.builder()
                .trustStorePath(path)
                .trustStorePassword(testKeyStores.trustStorePassword())
                .build()
                .toSSLContext();

        var trustStore = testKeyStores.trustStore();

        client = builder
                .registryClient(registryClient)
                .sslContext(sslContext)
                .trustStore(trustStore)
                .build();

        assertThat(client.getSslContext()).isNotSameAs(sslContext);
    }

    @Test
    void shouldUseSslContextWhenSetAfterKeyStore() {
        var path = testKeyStores.requiredTrustStorePathAsString();
        var sslContext = TlsContextConfiguration.builder()
                .trustStorePath(path)
                .trustStorePassword(testKeyStores.trustStorePassword())
                .build()
                .toSSLContext();

        var keyStore = testKeyStores.keyStore();

        client = builder
                .registryClient(registryClient)
                .keyStore(keyStore, testKeyStores.keyStorePasswordAsArray())
                .sslContext(sslContext)
                .build();

        assertThat(client.getSslContext()).isSameAs(sslContext);
    }

    @Test
    void shouldUseSslContextWhenSetAfterTrustStore() {
        var path = testKeyStores.requiredTrustStorePathAsString();
        var sslContext = TlsContextConfiguration.builder()
                .trustStorePath(path)
                .trustStorePassword(testKeyStores.trustStorePassword())
                .build()
                .toSSLContext();

        var trustStore = testKeyStores.trustStore();

        client = builder
                .registryClient(registryClient)
                .trustStore(trustStore)
                .sslContext(sslContext)
                .build();

        assertThat(client.getSslContext()).isSameAs(sslContext);
    }

    @Test
    void shouldSetCustomProperties() {
        client = builder
                .registryClient(registryClient)
                .property(ClientProperties.CONNECT_TIMEOUT, 500)
                .property(ClientProperties.READ_TIMEOUT, 750)
                .property(ClientProperties.FOLLOW_REDIRECTS, false)
                .property(ClientProperties.REQUEST_ENTITY_PROCESSING, "BUFFERED")
                .property(ClientProperties.CHUNKED_ENCODING_SIZE, 8_192)
                .build();

        assertThat(client.getConfiguration().getProperties())
                .contains(
                        entry(ClientProperties.CONNECT_TIMEOUT, 500),
                        entry(ClientProperties.READ_TIMEOUT, 750),
                        entry(ClientProperties.FOLLOW_REDIRECTS, false),
                        entry(ClientProperties.REQUEST_ENTITY_PROCESSING, "BUFFERED"),
                        entry(ClientProperties.CHUNKED_ENCODING_SIZE, 8_192)
                );
    }

    @Test
    void shouldReplaceConfigurationState() {
        var existingBuilder = jakarta.ws.rs.client.ClientBuilder.newBuilder()
                .property(ClientProperties.CONNECT_TIMEOUT, 1_000)
                .property(ClientProperties.READ_TIMEOUT, 2_000)
                .property(ClientProperties.FOLLOW_REDIRECTS, false)
                .property(ClientProperties.CHUNKED_ENCODING_SIZE, 8_192);

        client = builder
                .registryClient(registryClient)
                .withConfig(existingBuilder.getConfiguration())
                .build();

        assertThat(client.getConfiguration().getProperties())
                .contains(
                        entry(ClientProperties.CONNECT_TIMEOUT, 1_000),
                        entry(ClientProperties.READ_TIMEOUT, 2_000),
                        entry(ClientProperties.FOLLOW_REDIRECTS, false),
                        entry(ClientProperties.CHUNKED_ENCODING_SIZE, 8_192)
                );
    }

    @Test
    void shouldReplaceAndDiscardPreviousProperties() {
        client = builder
                .registryClient(registryClient)
                .property(ClientProperties.FOLLOW_REDIRECTS, false)
                .withConfig(jakarta.ws.rs.client.ClientBuilder.newBuilder().getConfiguration())
                .build();

        assertThat(client.getConfiguration().getProperties())
                .doesNotContainKey(ClientProperties.FOLLOW_REDIRECTS);
    }

    @Test
    void shouldNotAffectSslContextOrHostnameVerifier() {
        var path = testKeyStores.requiredTrustStorePathAsString();
        var sslContext = TlsContextConfiguration.builder()
                .trustStorePath(path)
                .trustStorePassword(testKeyStores.trustStorePassword())
                .build()
                .toSSLContext();

        var verifier = new NoopHostnameVerifier();

        client = builder
                .registryClient(registryClient)
                .sslContext(sslContext)
                .hostnameVerifier(verifier)
                .withConfig(jakarta.ws.rs.client.ClientBuilder.newBuilder().getConfiguration())
                .build();

        assertThat(client.getSslContext()).isSameAs(sslContext);
        assertThat(client.getHostnameVerifier()).isSameAs(verifier);
    }

    @Test
    void shouldRegisterComponentClasses() {
        client = builder
                .registryClient(registryClient)
                .registerComponentClass(MetricsFeature.class)
                .registerComponentClass(LoggingFeature.class)
                .build();

        assertThat(isFeatureRegisteredByClass(client, MetricsFeature.class)).isTrue();
        assertThat(isFeatureRegisteredByClass(client, LoggingFeature.class)).isTrue();
    }

    @Test
    void shouldRegisterComponents() {
        var metricsFeature = new MetricsFeature(new MetricRegistry());
        var loggingFeature = new LoggingFeature();

        client = builder
                .registryClient(registryClient)
                .registerComponent(metricsFeature)
                .registerComponent(loggingFeature)
                .build();

        assertThat(isFeatureRegisteredByObject(client, metricsFeature)).isTrue();
        assertThat(isFeatureRegisteredByObject(client, loggingFeature)).isTrue();
    }

    @Test
    void shouldAcceptGivenRegistryClient() {
        registryClient = mock(RegistryClient.class);

        client = builder.registryClient(registryClient).build();

        assertThat(client.getRegistryClient()).isSameAs(registryClient);
    }

    @Test
    void shouldRegisterMultipartFeatureWhenRequested() {
        client = builder.registryClient(registryClient).multipart().build();

        assertThat(isFeatureRegisteredByClass(client, MultiPartFeature.class)).isTrue();
    }

    @Test
    void shouldNotRegisterHeadersSupplierWhenNull() {
        client = builder.registryClient(registryClient).build();

        assertThat(isFeatureRegisteredByClass(client, AddHeadersClientRequestFilter.class)).isFalse();
    }

    @Test
    void shouldRegisterHeadersSupplierWhenNonNull() {
        client = builder
                .registryClient(registryClient)
                .headersSupplier(() -> Map.of("X-Custom-Value", "Foo-42"))
                .build();

        assertThat(isFeatureRegisteredByClass(client, AddHeadersClientRequestFilter.class)).isTrue();
    }

    @Test
    void shouldRegisterHeadersMultivaluedSupplierWhenNonNull() {
        client = builder
                .registryClient(registryClient)
                .headersMultivaluedSupplier(() -> {
                    var headers = new MultivaluedHashMap<String, Object>();
                    headers.putSingle("X-Custom-Value", "Foo-42");
                    headers.put("Accept", List.of("application/json", "application/xml"));
                    return headers;
                })
                .build();

        assertThat(isFeatureRegisteredByClass(client, AddHeadersClientRequestFilter.class)).isTrue();
    }

}
