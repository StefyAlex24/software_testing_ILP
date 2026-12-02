package de.campusshop.dispatch.controller;

import de.campusshop.dispatch.dto.DispatchManifest;
import de.campusshop.dispatch.service.ManifestReader;
import de.campusshop.dispatch.service.ShipmentRegistrationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Clock;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Checks request parsing, validation and error responses at the controller.
 * Registration is mocked so I can check that invalid requests never reach it.
 */
@WebMvcTest(ManifestController.class)
@Import(ManifestReader.class)
class ManifestValidationTest {

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private ShipmentRegistrationService registration;

    @MockitoBean
    private Clock clock;

    private static final String VALID_JSON = """
            {
              "manifestNo": "MANIFEST",
              "carrier": {
                "carrierId": "CARRIER",
                "name": "Campus Couriers",
                "contactEmail": "ops@example.com"
              },
              "dispatchDate": "2026-11-20",
              "parcels": [{"tariffCode": "TRF-1", "weightKg": 1}]
            }
            """;

    /** Fixes the error timestamp so its value can be asserted exactly. */
    @BeforeEach
    void setUp() {
        when(clock.instant()).thenReturn(Instant.parse("2026-11-20T09:15:00Z"));
    }

    /** Checks missing and blank fields not covered by the original API tests. */
    @Test
    void additionalInvalidFieldsAreRejectedBeforeRegistration() throws Exception {
        // Renaming a property makes the required field absent while keeping valid JSON.
        String[][] cases = {
                {VALID_JSON.replace("\"manifestNo\":", "\"unusedManifestNo\":"),
                        "manifestNo"},
                {VALID_JSON.replace("\"MANIFEST\"", "\" \""), "manifestNo"},
                {VALID_JSON.replace("\"carrier\":", "\"unusedCarrier\":"),
                        "carrier"},
                {VALID_JSON.replace("\"contactEmail\":", "\"unusedContactEmail\":"),
                        "carrier.contactEmail"},
                {VALID_JSON.replace("\"ops@example.com\"", "\" \""),
                        "carrier.contactEmail"},
                {VALID_JSON.replace("\"dispatchDate\":", "\"unusedDispatchDate\":"),
                        "dispatchDate"},
                {VALID_JSON.replace("\"parcels\":", "\"unusedParcels\":"),
                        "parcels"},
                {VALID_JSON.replace(
                        "[{\"tariffCode\": \"TRF-1\", \"weightKg\": 1}]", "[null]"),
                        "parcels"},
                {VALID_JSON.replace("\"TRF-1\"", "\" \""), "tariffCode"},
                {VALID_JSON.replace("\"tariffCode\":", "\"unusedTariffCode\":"),
                        "tariffCode"},
                {VALID_JSON.replace("\"weightKg\":", "\"unusedWeight\":"),
                        "weightKg"}
        };

        for (String[] testCase : cases) {
            mvc.perform(post("/dispatch/manifests")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(testCase[0]))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.path").value("/dispatch/manifests"))
                    .andExpect(jsonPath("$.violations[0]")
                            .value(containsString(testCase[1])));
        }

        verifyNoInteractions(registration);
    }

    /** Checks that broken JSON syntax gets the malformed manifest error. */
    @Test
    void truncatedJsonIsRejectedAsMalformed() throws Exception {
        mvc.perform(post("/dispatch/manifests")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"manifestNo\":"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("MALFORMED_MANIFEST"))
                .andExpect(jsonPath("$.path").value("/dispatch/manifests"));

        verifyNoInteractions(registration);
    }

    /** Checks values that cannot be converted to the expected Java types. */
    @Test
    void wrongFieldTypesAreRejectedBeforeRegistration() throws Exception {
        String[] cases = {
                VALID_JSON.replace("2026-11-20", "not-a-date"),
                VALID_JSON.replace("\"weightKg\": 1", "\"weightKg\": \"heavy\"")
        };

        for (String body : cases) {
            mvc.perform(post("/dispatch/manifests")
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.violations").isNotEmpty());
        }

        verifyNoInteractions(registration);
    }

    /** Checks that JSON null is rejected as input, rather than causing a 500. */
    @Test
    void jsonNullIsRejectedAsInvalidInput() throws Exception {
        mvc.perform(post("/dispatch/manifests")
                        .contentType(MediaType.APPLICATION_JSON).content("null"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.violations").isNotEmpty());

        verifyNoInteractions(registration);
    }

    /** Checks the generic error format without exposing internal error details. */
    @Test
    void unexpectedFailureReturnsAStableErrorWithoutInternalDetails() throws Exception {
        when(registration.register(
                any(DispatchManifest.class), any(byte[].class)
        )).thenThrow(new IllegalStateException("STORAGE_FAILURE_MARKER"));

        String response = mvc.perform(post("/dispatch/manifests")
                        .contentType(MediaType.APPLICATION_JSON).content(VALID_JSON))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.errorCode").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.detail").value("Unexpected server error"))
                .andExpect(jsonPath("$.occurredAt").value("2026-11-20T09:15:00Z"))
                .andExpect(jsonPath("$.path").value("/dispatch/manifests"))
                .andReturn().getResponse().getContentAsString();

        assertThat(response).doesNotContain("STORAGE_FAILURE_MARKER");
    }
}