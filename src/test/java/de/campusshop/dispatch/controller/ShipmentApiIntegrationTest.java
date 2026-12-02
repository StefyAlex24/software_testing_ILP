package de.campusshop.dispatch.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.campusshop.dispatch.dto.ShipmentRecord;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.model.ShipmentState;
import de.campusshop.dispatch.repository.ManifestArchive;
import de.campusshop.dispatch.repository.ShipmentRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Exercises the API with memory repositories and simulated tariffs.
 * Checks complete request flows without needing Docker.
 */
@SpringBootTest(properties = "tariff-service.mode=simulation")
@ActiveProfiles("inmemory")
@AutoConfigureMockMvc
class ShipmentApiIntegrationTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ShipmentRepository shipmentRepository;

    @Autowired
    private ManifestArchive manifestArchive;

    /** Builds a valid request, keeping an unknown field to check raw archiving. */
    private String validJson(String manifestNo, String carrierId) {
        return """
                {
                  "manifestNo": "MANIFEST_NUMBER",
                  "carrier": {
                    "carrierId": "CARRIER_ID",
                    "name": "Campus Couriers",
                    "contactEmail": "ops@example.com"
                  },
                  "dispatchDate": "2026-11-20",
                  "originWarehouse": "EDI-01",
                  "parcels": [
                    {"tariffCode": "TRF-1", "weightKg": 2.5},
                    {"tariffCode": "TRF-2", "weightKg": 0.8}
                  ],
                  "carrierInternalNotes": "must be preserved"
                }
                """
                .replace("MANIFEST_NUMBER", manifestNo)
                .replace("CARRIER_ID", carrierId);
    }

    /** Removes this test's stored objects even if an assertion fails. */
    private void cleanUp(ShipmentRecord registered) {
        try {
            manifestArchive.remove(registered.manifestKey());
        } finally {
            shipmentRepository.remove(registered.shipmentRef());
        }
    }

    /** Checks that the health endpoint responds successfully. */
    @Test
    void healthIsUp() throws Exception {
        mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk());
    }

    /** Checks registration, storage, read endpoints and deletion together. */
    @Test
    void registerReadListAndDelete() throws Exception {
        String manifestNo = UUID.randomUUID().toString();
        String carrierId = UUID.randomUUID().toString();
        byte[] raw = validJson(manifestNo, carrierId)
                .getBytes(StandardCharsets.UTF_8);

        String response = mvc.perform(post("/dispatch/manifests")
                        .contentType(MediaType.APPLICATION_JSON).content(raw))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.manifestNo").value(manifestNo))
                .andExpect(jsonPath("$.carrierId").value(carrierId))
                .andExpect(jsonPath("$.state").value("REGISTERED"))
                .andExpect(jsonPath("$.parcelCount").value(2))
                .andExpect(jsonPath("$.totalCharge").value(16.99))
                .andExpect(jsonPath("$.parcels[0].rating").value("RATED"))
                .andExpect(jsonPath("$.parcels[0].charge").value(8.25))
                .andExpect(jsonPath("$.parcels[1].rating").value("RATED"))
                .andExpect(jsonPath("$.parcels[1].charge").value(8.74))
                .andReturn().getResponse().getContentAsString();

        ShipmentRecord registered = objectMapper.readValue(response, ShipmentRecord.class);
        String ref = registered.shipmentRef();
        String key = "manifests/" + carrierId + "/" + ref + ".json";

        try {
            assertThat(ref).isNotBlank();
            assertThat(registered.manifestKey()).isEqualTo(key);

            ShipmentItem stored = shipmentRepository.get(ref).orElseThrow();
            assertThat(stored.shipmentRef()).isEqualTo(ref);
            assertThat(stored.manifestNo()).isEqualTo(manifestNo);
            assertThat(stored.carrierId()).isEqualTo(carrierId);
            assertThat(stored.parcelCount()).isEqualTo(2);
            assertThat(stored.totalCharge()).isEqualByComparingTo("16.99");
            assertThat(manifestArchive.fetch(key).orElseThrow()).isEqualTo(raw);

            mvc.perform(get("/shipments/{ref}", ref))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.shipmentRef").value(ref))
                    .andExpect(jsonPath("$.manifestKey").value(key))
                    .andExpect(jsonPath("$.totalCharge").value(16.99));

            // Compare the bytes so unknown fields cannot silently disappear.
            mvc.perform(get("/shipments/{ref}/manifest", ref))
                    .andExpect(status().isOk())
                    .andExpect(content().bytes(raw));

            mvc.perform(get("/carriers/{carrier}/shipments", carrierId))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(1))
                    .andExpect(jsonPath("$[0].shipmentRef").value(ref));

            mvc.perform(delete("/shipments/{ref}", ref))
                    .andExpect(status().isNoContent());

            assertThat(shipmentRepository.get(ref)).isEmpty();
            assertThat(manifestArchive.fetch(key)).isEmpty();

            mvc.perform(get("/shipments/{ref}", ref))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.errorCode").value("SHIPMENT_NOT_FOUND"));
        } finally {
            cleanUp(registered);
        }
    }

    /** Checks the original invalid input cases and absence of stored summaries. */
    @Test
    void invalidManifestsAreRejected() throws Exception {
        String manifestNo = UUID.randomUUID().toString();
        String carrierId = UUID.randomUUID().toString();
        String valid = validJson(manifestNo, carrierId);

        String parcels = """
                [
                    {"tariffCode": "TRF-1", "weightKg": 2.5},
                    {"tariffCode": "TRF-2", "weightKg": 0.8}
                  ]""";

        String[] invalidManifests = {
                valid.replace("\"carrierId\":", "\"unusedCarrierId\":"),
                valid.replace("ops@example.com", "not-valid-email"),
                valid.replace(parcels, "[]"),
                valid.replace("\"weightKg\": 2.5", "\"weightKg\": 0"),
                valid.replace("\"weightKg\": 2.5", "\"weightKg\": -1")
        };

        for (String invalid : invalidManifests) {
            mvc.perform(post("/dispatch/manifests")
                            .contentType(MediaType.APPLICATION_JSON).content(invalid))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.path").value("/dispatch/manifests"));

            assertThat(shipmentRepository.manifestExists(manifestNo)).isFalse();
            assertThat(shipmentRepository.listByCarrier(carrierId)).isEmpty();
        }
    }

    /** Checks that a duplicate request preserves the first summary and archive. */
    @Test
    void duplicateManifestIsAConflict() throws Exception {
        String manifestNo = UUID.randomUUID().toString();
        String carrierId = UUID.randomUUID().toString();
        byte[] raw = validJson(manifestNo, carrierId)
                .getBytes(StandardCharsets.UTF_8);

        String response = mvc.perform(post("/dispatch/manifests")
                        .contentType(MediaType.APPLICATION_JSON).content(raw))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.manifestNo").value(manifestNo))
                .andReturn().getResponse().getContentAsString();

        ShipmentRecord registered = objectMapper.readValue(response, ShipmentRecord.class);

        try {
            ShipmentItem original = shipmentRepository.get(
                    registered.shipmentRef()
            ).orElseThrow();

            mvc.perform(post("/dispatch/manifests")
                            .contentType(MediaType.APPLICATION_JSON).content(raw))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.errorCode").value("DUPLICATE_MANIFEST"))
                    .andExpect(jsonPath("$.path").value("/dispatch/manifests"));

            assertThat(shipmentRepository.get(registered.shipmentRef()))
                    .contains(original);
            assertThat(manifestArchive.fetch(registered.manifestKey()).orElseThrow())
                    .isEqualTo(raw);

            mvc.perform(get("/carriers/{carrier}/shipments", carrierId))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(1))
                    .andExpect(jsonPath("$[0].shipmentRef")
                            .value(registered.shipmentRef()));

            mvc.perform(delete("/shipments/{ref}", registered.shipmentRef()))
                    .andExpect(status().isNoContent());
        } finally {
            cleanUp(registered);
        }
    }

    /** Checks the valid side of the zero weight boundary through the full API. */
    @Test
    void smallPositiveWeightIsAcceptedAndPriced() throws Exception {
        String json = validJson(
                UUID.randomUUID().toString(), UUID.randomUUID().toString()
        ).replace("\"weightKg\": 2.5", "\"weightKg\": 0.0001");

        byte[] raw = json.getBytes(StandardCharsets.UTF_8);
        String response = mvc.perform(post("/dispatch/manifests")
                        .contentType(MediaType.APPLICATION_JSON).content(raw))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();

        ShipmentRecord registered = objectMapper.readValue(response, ShipmentRecord.class);

        try {
            assertThat(registered.parcels().get(0).weightKg())
                    .isEqualByComparingTo("0.0001");
            assertThat(registered.parcels().get(0).charge())
                    .isEqualByComparingTo("4.95");

            // The second parcel still costs 8.74, so the total is 13.69.
            assertThat(registered.totalCharge()).isEqualByComparingTo("13.69");
            assertThat(shipmentRepository.get(registered.shipmentRef())).isPresent();
            assertThat(manifestArchive.fetch(registered.manifestKey()).orElseThrow())
                    .isEqualTo(raw);
        } finally {
            cleanUp(registered);
        }
    }

    /** Checks unknown references and a stored summary whose archive is missing. */
    @Test
    void missingResourcesReturnTheDocumentedNotFoundResponse() throws Exception {
        String unknown = UUID.randomUUID().toString();

        mvc.perform(get("/shipments/{ref}/manifest", unknown))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("SHIPMENT_NOT_FOUND"));

        mvc.perform(delete("/shipments/{ref}", unknown))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("SHIPMENT_NOT_FOUND"));

        String ref = UUID.randomUUID().toString();
        String carrier = UUID.randomUUID().toString();
        ShipmentItem item = new ShipmentItem(
                ref, UUID.randomUUID().toString(), carrier,
                LocalDate.parse("2026-11-20"),
                Instant.parse("2026-11-20T09:15:00Z"),
                ShipmentState.REGISTERED, 1, new BigDecimal("6.27"),
                "manifests/" + carrier + "/" + ref + ".json"
        );

        // Store only the summary to model an archive that has disappeared.
        shipmentRepository.put(item);
        try {
            mvc.perform(get("/shipments/{ref}", ref))
                    .andExpect(status().isOk());

            mvc.perform(get("/shipments/{ref}/manifest", ref))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.errorCode").value("SHIPMENT_NOT_FOUND"));

            assertThat(shipmentRepository.get(ref)).contains(item);
        } finally {
            shipmentRepository.remove(ref);
        }
    }
}