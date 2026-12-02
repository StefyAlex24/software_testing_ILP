package de.campusshop.dispatch.service;

import de.campusshop.dispatch.model.Tariff;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Prices one parcel: {@code (baseFee + pricePerKg × weightKg) × (1 + fuelSurchargeRate)}, rounded
 * half-up to two decimals. Uses formula in CW2 section 3.3. Uses BigDecimal throughout.
 */
@Component
public class ChargeCalculator {
    /**
     * applies the equation mentioned above. Rounds once after complete calculation.
     * @param tariff pricing details returned for the parcel
     * @param weightKg the parcel weight, kg
     * @return charge rounded HALF_UP to 2dp
     */
    public BigDecimal charge(Tariff tariff, BigDecimal weightKg) {
        BigDecimal weightCharge = tariff.pricePerKg().multiply(weightKg);
        BigDecimal preSupercharge = tariff.baseFee().add(weightCharge);
        BigDecimal superchargeMult = BigDecimal.ONE.add(tariff.fuelSurchargeRate());

        return preSupercharge.multiply(superchargeMult).setScale(2, RoundingMode.HALF_UP);
    }
}
