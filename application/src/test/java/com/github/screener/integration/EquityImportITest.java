package com.github.screener.integration;

import com.github.screener.entity.DailyEquityData;
import com.github.screener.integration.testcontainers.postgres.PostgresTestContainerContextCustomizerFactory.PostgresTestContainer;
import com.github.screener.repository.DailyEquityDataRepository;
import com.github.screener.service.EquityService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.File;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * End-to-end test of {@link EquityService} against a trimmed copy of a real NSE full bhavcopy
 * (sec_bhavdata_full_24112026.csv). The fixture's trade date is rewritten to today so rows always land
 * in an existing daily_equity_data partition, however long after the fixture was captured this runs.
 */
@SpringBootTest
@PostgresTestContainer
@ActiveProfiles("test")
class EquityImportITest {

    private static final String FIXTURE = "daily-report/equity/sec_bhavdata_full_24112026.csv";
    private static final String FIXTURE_DATE = "23-Nov-2026";
    private static final DateTimeFormatter CSV_DATE_FORMATTER = DateTimeFormatter.ofPattern("dd-MMM-yyyy", Locale.ENGLISH);

    @Autowired
    private EquityService equityService;
    @Autowired
    private DailyEquityDataRepository dailyEquityDataRepository;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @TempDir
    private File csvFolder;

    private LocalDate today;

    @BeforeEach
    void setUp() {
        dailyEquityDataRepository.deleteAll();
        ReflectionTestUtils.setField(equityService, "folder", csvFolder);
        // Partitions were created from the database's CURRENT_DATE, so use its clock rather than the JVM's.
        today = jdbcTemplate.queryForObject("SELECT CURRENT_DATE", LocalDate.class);
    }

    @Test
    void shouldPersistOnlyEqRowsFromRealBhavcopy() throws IOException {
        copyFixtureForToday(UnaryOperator.identity());

        importAndAwaitCompletion();

        // BE, GS, SM and ST rows in the fixture (21STCENMGM, 601GS2028, AATMAJ, AARADHYA) must be skipped.
        assertThat(dailyEquityDataRepository.findAll())
                .extracting(r -> r.getId().getSymbol())
                .containsExactlyInAnyOrder("20MICRONS", "360ONE", "HDFCBANK", "INFY", "RELIANCE", "TCS");

        DailyEquityData reliance = find("RELIANCE");
        assertThat(reliance.getPreviousClose()).isEqualByComparingTo("1377.50");
        assertThat(reliance.getOpenPrice()).isEqualByComparingTo("1381.00");
        assertThat(reliance.getHighPrice()).isEqualByComparingTo("1390.00");
        assertThat(reliance.getLowPrice()).isEqualByComparingTo("1346.90");
        assertThat(reliance.getLastPrice()).isEqualByComparingTo("1351.00");
        assertThat(reliance.getClosePrice()).isEqualByComparingTo("1351.00");
        assertThat(reliance.getAveragePrice()).isEqualByComparingTo("1360.65");
        assertThat(reliance.getTotalTradedQuantity()).isEqualTo(15_392_522L);
        assertThat(reliance.getTurnover()).isEqualTo(20_943_769_000L);   // 209437.69 lakhs
        assertThat(reliance.getNumberOfTrades()).isEqualTo(207_772L);
        assertThat(reliance.getDeliveryQuantity()).isEqualTo(8_298_098L);
        assertThat(reliance.getDeliveryPercentage()).isEqualByComparingTo("53.91");
        assertThat(reliance.getRowCreateDt()).isNotNull();
    }

    @Test
    void shouldUpdateExistingRowsWhenSameDayIsImportedAgain() throws IOException {
        copyFixtureForToday(UnaryOperator.identity());
        importAndAwaitCompletion();

        copyFixtureForToday(csv -> csv.replace(
                "TCS, EQ, " + today.format(CSV_DATE_FORMATTER) + ", 2376.20, 2420.00, 2501.90, 2401.00, 2460.00, 2460.00",
                "TCS, EQ, " + today.format(CSV_DATE_FORMATTER) + ", 2376.20, 2420.00, 2501.90, 2401.00, 2460.00, 2475.00"));
        importAndAwaitCompletion();

        assertThat(dailyEquityDataRepository.findAll()).hasSize(6);
        assertThat(find("TCS").getClosePrice()).isEqualByComparingTo(new BigDecimal("2475.00"));
    }

    private DailyEquityData find(String symbol) {
        return dailyEquityDataRepository
                .findById(new DailyEquityData.DailyEquityDataId(symbol, today))
                .orElseThrow();
    }

    private void copyFixtureForToday(UnaryOperator<String> edit) throws IOException {
        String csv = new ClassPathResource(FIXTURE).getContentAsString(StandardCharsets.UTF_8)
                .replace(FIXTURE_DATE, today.format(CSV_DATE_FORMATTER));
        Files.writeString(new File(csvFolder, "sec_bhavdata_full_today.csv").toPath(), edit.apply(csv));
    }

    private void importAndAwaitCompletion() {
        try {
            equityService.importDailyEquityData().get(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for the daily equity data import", e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("Daily equity data import did not complete successfully", e);
        }
    }
}
