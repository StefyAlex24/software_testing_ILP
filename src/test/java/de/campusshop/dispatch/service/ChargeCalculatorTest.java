package de.campusshop.dispatch.service;

import de.campusshop.dispatch.model.Tariff;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Checks the pricing examples and rounding behaviour from CW2 section 3.3.
 * Exercises the calculator directly without Spring or external dependencies.
 */
public class ChargeCalculatorTest {

    private ChargeCalculator testCalculator = new  ChargeCalculator();

    /** Checks the standard and express examples: 8.25 and 8.74. */
    @Test
    void testCalculateCharge() {
        Tariff testStandardTariff = new Tariff(
                "TRF-1",
                "Standard",
                new BigDecimal("4.50"),
                new BigDecimal("1.20"),
                new BigDecimal("0.10")
        );

        Tariff testExpressTariff = new Tariff(
                "TRF-2",
                "Express",
                new BigDecimal("6.00"),
                new BigDecimal("2.00"),
                new BigDecimal("0.15")
        );

        BigDecimal testStandardCharge = testCalculator.charge(testStandardTariff, new BigDecimal("2.5"));
        BigDecimal testExpressCharge = testCalculator.charge(testExpressTariff, new BigDecimal("0.8"));

        assertThat(testStandardCharge).isEqualByComparingTo("8.25");
        assertThat(testExpressCharge).isEqualByComparingTo("8.74");
    }

    /** Checks the exact halfway value, which must round up under HALF_UP. */
    @Test
    void exactHalfRoundsUp() {
        Tariff testTariff = new Tariff(
                "NA", "Test Rounding",
                new BigDecimal("1.00"),
                new BigDecimal("0.005"),
                BigDecimal.ZERO
        );

        BigDecimal testCharge = testCalculator.charge(testTariff, BigDecimal.ONE);

        // This distinguishes HALF_UP from HALF_EVEN.
        assertThat(testCharge).isEqualByComparingTo("1.01");
        assertThat(testCharge.scale()).isEqualTo(2);
    }


    /** Checks that 1.004 rounds down to 1.00 with two decimal places. */
    @Test
    void belowHalfRoundsDown() {
        Tariff testTariff = new Tariff(
                "NA",
                "Test Rounding",
                new BigDecimal("1.00"),
                new BigDecimal("0.004"),
                BigDecimal.ZERO
        );

        BigDecimal testCharge = testCalculator.charge(testTariff, BigDecimal.ONE);

        assertThat(testCharge).isEqualByComparingTo("1.00");
        assertThat(testCharge.scale()).isEqualTo(2);
    }

    /** Checks that rounding happens after the fuel surcharge is applied. */
    @Test
    void roundsAfterSupercharge() {
        Tariff testTariff = new Tariff(
                "NA",
                "Test Rounding",
                new BigDecimal("1.00"),
                new BigDecimal("0.004"),
                new BigDecimal("0.50")
        );

        BigDecimal testCharge = testCalculator.charge(testTariff, BigDecimal.ONE);

        // 1.004 * 1.5 = 1.506 -> 1.51 2dp, rounding early would produce 1.50
        assertThat(testCharge).isEqualByComparingTo("1.51");
    }

}
