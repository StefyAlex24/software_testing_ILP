package de.campusshop.dispatch.client;

import de.campusshop.dispatch.dto.TariffResponse;
import de.campusshop.dispatch.mapper.ManifestMapper;
import de.campusshop.dispatch.model.Tariff;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.Optional;

/**
 * Calls the external tariff service ({@code GET {url}/tariffs/{tariffCode}}).
 *
 * <p>Base URL and timeouts are already set on the injected {@link RestClient} in
 * {@link de.campusshop.dispatch.config.TariffClientConfig}.
 *
 * Looks up tariffs through external HTTP service. Injected RestClient already configured.
 * Failed lookups return empty Optional so registration can keep affected parcel as UNRATED
 * (required by CW2 section 3.2)
 */
@Component
@ConditionalOnProperty(name = "tariff-service.mode", havingValue = "rest", matchIfMissing = true)
public class RestTariffClient implements TariffClient {

    private static final Logger log = LoggerFactory.getLogger(RestTariffClient.class);

    private final RestClient restClient;
    private final ManifestMapper mapper;

    public RestTariffClient(RestClient tariffRestClient, ManifestMapper mapper) {
        this.restClient = tariffRestClient;
        this.mapper = mapper;
    }

    /**
     * Calls the tariff service and maps the JSON to the internal model. A {@code 404}, a timeout or
     * any other failure must end as an empty result, never as an exception.
     * @param tariffCode code supplied in manifest
     * @ return tariff, or empty if no tariff or failed lookup
     */
    @Override
    public Optional<Tariff> findTariff(String tariffCode) {
        try{
            TariffResponse response = restClient.get()
                    .uri("/tariffs/{tariffCode}", tariffCode)
                    .retrieve()
                    .body(TariffResponse.class);

            // response with no body can't provide prices for this parcel
            if (response == null) {
                log.warn("Empty tariff response tariffCode={}", tariffCode);
                return Optional.empty();
            }

            return Optional.of(mapper.toTariff(response));  // Jackson read JSO into TariffResponse so we map it into our domain model
        } catch (RuntimeException e) {  // empty results treated as UNRATED (registration shouldn't stop)
            log.warn("Failed tariff lookup tariffCode={}", tariffCode, e);
            return Optional.empty();
        }
    }
}
