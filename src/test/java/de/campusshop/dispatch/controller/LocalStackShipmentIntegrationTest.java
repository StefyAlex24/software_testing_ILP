package de.campusshop.dispatch.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.campusshop.dispatch.client.TariffClient;
import de.campusshop.dispatch.dto.*;
import de.campusshop.dispatch.mapper.ManifestMapper;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.model.ShipmentState;
import de.campusshop.dispatch.repository.*;
import de.campusshop.dispatch.service.ChargeCalculator;
import de.campusshop.dispatch.service.ShipmentRegistrationService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Exercises registration and retrieval through MockMvc using the real
 * S3 and DynamoDB repositories against LocalStack.
 * Requires the supplied LocalStack and aws-init Compose services.
 * Tariffs are simulated so the test does not call the external tariff service.
 */
@SpringBootTest(properties = {
        "tariff-service.mode=simulation",
        "dispatch.aws.endpoint=http://localhost:4566",
        "dispatch.aws.region=eu-central-1",
        "dispatch.aws.access-key=test",
        "dispatch.aws.secret-key=test",
        "dispatch.archive.bucket=campusshop-dispatch-manifests",
        "dispatch.shipments.table=campusshop-shipments"
})
// this profile doesn't activate the in-memory repository repacements
@ActiveProfiles("localstack")
@AutoConfigureMockMvc
public class LocalStackShipmentIntegrationTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private DynamoShipmentRepository shipmentRepository;

    @Autowired
    private S3ManifestArchive manifestArchive;

    /** Checks registration, stored attributes, exact archived bytes, reads,
     * index lookups, duplicate rejection and deletion against LocalStack. */
    @Test
    void registerRetrieveAndDeleteOnLocalStack() throws Exception {
        String manifestNo = UUID.randomUUID().toString();
        String carrierId = UUID.randomUUID().toString();

        String json = """
                {
                  "manifestNo": "MANIFEST_NUMBER",
                  "carrier": {
                    "carrierId": "CARRIER_ID",
                    "name": "Campus Couriers",
                    "contactEmail": "ops@campus-couriers.example"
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

        byte[] raw = json.getBytes(StandardCharsets.UTF_8);
        String response = mvc.perform(post("/dispatch/manifests")
                        .contentType(MediaType.APPLICATION_JSON).content(raw))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();

        ShipmentRecord registered = objectMapper.readValue(response, ShipmentRecord.class);
        String ref = registered.shipmentRef();
        String key = "manifests/" + carrierId + "/" + ref + ".json";

        try {
            assertThat(registered.manifestKey()).isEqualTo(key);
            assertThat(registered.totalCharge()).isEqualByComparingTo("16.99");

            ShipmentItem stored = shipmentRepository.get(ref).orElseThrow();
            assertThat(stored.shipmentRef()).isEqualTo(ref);
            assertThat(stored.manifestNo()).isEqualTo(manifestNo);
            assertThat(stored.carrierId()).isEqualTo(carrierId);
            assertThat(stored.dispatchDate()).isEqualTo(LocalDate.parse("2026-11-20"));
            assertThat(stored.registeredAt()).isEqualTo(registered.registeredAt());
            assertThat(stored.state()).isEqualTo(ShipmentState.REGISTERED);
            assertThat(stored.parcelCount()).isEqualTo(2);
            assertThat(stored.totalCharge()).isEqualByComparingTo("16.99");
            assertThat(stored.manifestKey()).isEqualTo(key);
            assertThat(manifestArchive.fetch(key).orElseThrow()).isEqualTo(raw);

            mvc.perform(get("/shipments/{ref}", ref))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.shipmentRef").value(ref))
                    .andExpect(jsonPath("$.totalCharge").value(16.99));

            mvc.perform(get("/shipments/{ref}/manifest", ref))
                    .andExpect(status().isOk())
                    .andExpect(content().bytes(raw));

            mvc.perform(get("/carriers/{carrier}/shipments", carrierId))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(1))
                    .andExpect(jsonPath("$[0].shipmentRef").value(ref));

            mvc.perform(post("/dispatch/manifests")
                            .contentType(MediaType.APPLICATION_JSON).content(raw))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.errorCode").value("DUPLICATE_MANIFEST"));

            assertThat(shipmentRepository.get(ref)).contains(stored);
            assertThat(manifestArchive.fetch(key).orElseThrow()).isEqualTo(raw);

            mvc.perform(delete("/shipments/{ref}", ref))
                    .andExpect(status().isNoContent());

            assertThat(shipmentRepository.get(ref)).isEmpty();
            assertThat(manifestArchive.fetch(key)).isEmpty();

            mvc.perform(get("/shipments/{ref}", ref))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.errorCode").value("SHIPMENT_NOT_FOUND"));
        } finally {
            try {
                manifestArchive.remove(key);
            } finally {
                shipmentRepository.remove(ref);
            }
        }
    }

    /** Checks the actual S3 object, rather than only verifying a remove call. */
    @Test
    void failedIndexWriteActuallyRemovesTheS3Object() throws Exception {
        checkRollback(false);
    }

    /**
     * Forces the summary write to fail after a real S3 write.
     * The flag controls whether archive cleanup is also made to fail.
     */
    private void checkRollback(boolean cleanupFails) throws Exception {
        ShipmentRepository failingRepository = mock(ShipmentRepository.class);
        ManifestArchive observedArchive = spy(manifestArchive);
        TariffClient tariffs = mock(TariffClient.class);

        when(tariffs.findTariff("UNKNOWN")).thenReturn(Optional.empty());

        RuntimeException writeFailure = new IllegalStateException("Index write failed");
        doThrow(writeFailure).when(failingRepository).put(any(ShipmentItem.class));

        if (cleanupFails) {
            doThrow(new IllegalStateException("Archive removal failed"))
                    .when(observedArchive).remove(anyString());
        }

        DispatchManifest manifest = new DispatchManifest(
                UUID.randomUUID().toString(),
                new CarrierDto(
                        UUID.randomUUID().toString(),
                        "Campus Couriers", "ops@example.com"
                ),
                LocalDate.parse("2026-11-20"), "EDI-01",
                List.of(new ParcelDto("UNKNOWN", BigDecimal.ONE))
        );
        byte[] raw = objectMapper.writeValueAsBytes(manifest);

        ShipmentRegistrationService service = new ShipmentRegistrationService(
                failingRepository, observedArchive, tariffs,
                new ChargeCalculator(), new ManifestMapper(),
                Clock.fixed(Instant.parse("2026-11-20T09:15:00Z"), ZoneOffset.UTC)
        );

        RuntimeException observedFailure = null;
        try {
            service.register(manifest, raw);
        } catch (RuntimeException failure) {
            observedFailure = failure;
        }

        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(observedArchive).archive(key.capture(), same(raw));

        try {
            assertThat(observedFailure).isSameAs(writeFailure);
            verify(failingRepository).put(any(ShipmentItem.class));

            if (cleanupFails) {
                assertThat(manifestArchive.fetch(key.getValue()).orElseThrow())
                        .isEqualTo(raw);
            } else {
                assertThat(manifestArchive.fetch(key.getValue())).isEmpty();
            }
        } finally {
            // Use the real archive so the injected failure cannot prevent cleanup.
            manifestArchive.remove(key.getValue());
        }
    }
}