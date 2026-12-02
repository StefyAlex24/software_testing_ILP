package de.campusshop.dispatch.client;

import de.campusshop.dispatch.dto.TariffResponse;
import de.campusshop.dispatch.mapper.ManifestMapper;
import de.campusshop.dispatch.model.Tariff;
import org.apache.http.client.UserTokenHandler;
import org.apache.http.impl.NoConnectionReuseStrategy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(
        classes = RestTariffClientTest.TestServerConfiguration.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT
)

@ActiveProfiles("tariff-client-test")
public class RestTariffClientTest {

    /**
     * Starts only the configuration needed for the local tariff test endpoint.
     * The test profile keeps this configuration out of other application tests.
     */
    @Configuration
    @EnableAutoConfiguration
    @Profile("tariff-client-test")
    static class TestServerConfiguration {
        /**
         * Supplies predictable responses: TRF-1 succeeds, TRF-2 returns 500,
         * and other codes return 404.
         */
        @Bean
        TestTariffController testTariffController() {
            return new TestTariffController();
        }
    }

    /**
     * Tests the real HTTP client against a small local test server.
     * The server supplies controlled 200, 404 and 500 responses.
     * No request is sent to the external reference tariff service.
     */
    @RestController
    @Profile("tariff-client-test")
    static class TestTariffController {

        @GetMapping("/tariffs/{tariffCode}")
        public ResponseEntity<TariffResponse> tariff(@PathVariable("tariffCode") String tariffCode) {
            if ("TRF-1".equals(tariffCode)) {
                TariffResponse testResponse = new TariffResponse(
                        "TRF-1",
                        "Standard",
                        new BigDecimal("4.50"),
                        new BigDecimal("1.20"),
                        new BigDecimal("0.10"),
                        2
                );

                return ResponseEntity.ok(testResponse);
            }

            if ("TRF-2".equals(tariffCode)) {
                return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
            }
            return ResponseEntity.notFound().build();
        }
    }

    // Spring selects free port and supplies it here for the test client
    @LocalServerPort
    private int port;
    private RestTariffClient tariffClient;

    // points real RestClient at this test server's assigned port
    @BeforeEach
    void setUp() {
        RestClient testRestClient = RestClient.builder().baseUrl("http://localhost:" + port).build();

        tariffClient = new RestTariffClient(testRestClient, new ManifestMapper());
    }

    /** Checks that a 200 JSON response is mapped into the internal tariff. */
    @Test
    void successfulLookupReturnsTariff() {
        Optional<Tariff> testResult = tariffClient.findTariff("TRF-1");

        assertThat(testResult).isPresent();

        Tariff testTariff = testResult.orElseThrow();

        assertThat(testTariff.code()).isEqualTo("TRF-1");
        assertThat(testTariff.serviceName()).isEqualTo("Standard");
        assertThat(testTariff.baseFee()).isEqualByComparingTo(new BigDecimal("4.50"));
        assertThat(testTariff.pricePerKg()).isEqualByComparingTo(new BigDecimal("1.20"));
        assertThat(testTariff.fuelSurchargeRate()).isEqualByComparingTo(new BigDecimal("0.10"));
    }

    /** Checks that a 404 response becomes Optional.empty(). */
    @Test
    void unknownTariffReturnsEmpty() {
        Optional<Tariff> testResult = tariffClient.findTariff("TRF-765");

        assertThat(testResult).isEmpty();
    }

    /** Checks that a 500 response becomes Optional.empty() rather than escaping. */
    @Test
    void serverErrorReturnsEmpty() {
        Optional<Tariff> testResult = tariffClient.findTariff("TRF-2");

        assertThat(testResult).isEmpty();
    }

}
