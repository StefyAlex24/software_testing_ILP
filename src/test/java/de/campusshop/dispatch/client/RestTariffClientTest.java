package de.campusshop.dispatch.client;

import de.campusshop.dispatch.dto.TariffResponse;
import de.campusshop.dispatch.mapper.ManifestMapper;
import de.campusshop.dispatch.model.Tariff;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Checks the real HTTP client against a small local test server.
 * The server controls the responses without calling the external tariff service.
 */
@SpringBootTest(
        classes = RestTariffClientTest.TestServerConfiguration.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT
)
@ActiveProfiles("tariff-client-test")
public class RestTariffClientTest {

    @LocalServerPort
    private int port;

    private RestTariffClient tariffClient;

    /** Points the client at the free port chosen by Spring. */
    @BeforeEach
    void setUp() {
        RestClient restClient = RestClient.builder()
                .baseUrl("http://localhost:" + port)
                .build();

        tariffClient = new RestTariffClient(restClient, new ManifestMapper());
    }

    /** Starts only the server needed by this test class. */
    @Configuration
    @EnableAutoConfiguration
    @Profile("tariff-client-test")
    static class TestServerConfiguration {

        @Bean
        TestTariffController testTariffController() {
            return new TestTariffController();
        }
    }

    /** Supplies a different response for each test tariff code. */
    @RestController
    @Profile("tariff-client-test")
    static class TestTariffController {

        @GetMapping(
                value = "/tariffs/{tariffCode}",
                produces = MediaType.APPLICATION_JSON_VALUE
        )
        public ResponseEntity<?> tariff(
                @PathVariable("tariffCode") String tariffCode
        ) {
            if ("TRF-1".equals(tariffCode)) {
                return ResponseEntity.ok(new TariffResponse(
                        "TRF-1", "Standard",
                        new BigDecimal("4.50"),
                        new BigDecimal("1.20"),
                        new BigDecimal("0.10"),
                        2
                ));
            }

            if ("TRF-2".equals(tariffCode)) {
                return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
            }

            if ("TRF-3".equals(tariffCode)) {
                return ResponseEntity.ok().build();
            }

            if ("TRF-4".equals(tariffCode)) {
                // HTTP succeeds, but the body cannot be parsed as tariff JSON.
                return ResponseEntity.ok("{broken json");
            }

            return ResponseEntity.notFound().build();
        }
    }

    /** Checks that a successful JSON response is mapped to the internal tariff. */
    @Test
    void successfulLookupReturnsTariff() {
        Optional<Tariff> result = tariffClient.findTariff("TRF-1");

        assertThat(result).isPresent();
        Tariff tariff = result.orElseThrow();

        assertThat(tariff.code()).isEqualTo("TRF-1");
        assertThat(tariff.serviceName()).isEqualTo("Standard");
        assertThat(tariff.baseFee()).isEqualByComparingTo("4.50");
        assertThat(tariff.pricePerKg()).isEqualByComparingTo("1.20");
        assertThat(tariff.fuelSurchargeRate()).isEqualByComparingTo("0.10");
    }

    /** Checks that a 404 response becomes an empty Optional. */
    @Test
    void unknownTariffReturnsEmpty() {
        assertThat(tariffClient.findTariff("TRF-765")).isEmpty();
    }

    /** Checks that a server error becomes an empty Optional. */
    @Test
    void serverErrorReturnsEmpty() {
        assertThat(tariffClient.findTariff("TRF-2")).isEmpty();
    }

    /** Checks that malformed JSON is handled as an unavailable tariff. */
    @Test
    void malformedSuccessfulResponseReturnsEmpty() {
        assertThat(tariffClient.findTariff("TRF-4")).isEmpty();
    }
}