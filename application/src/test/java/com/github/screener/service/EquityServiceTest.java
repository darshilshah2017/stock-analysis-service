package com.github.screener.service;

import com.github.screener.entity.DailyEquityData;
import com.github.screener.repository.DailyEquityDataRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class EquityServiceTest {

    // NSE full bhavcopy pads every header and value after the first with a leading space.
    private static final String HEADER = "SYMBOL, SERIES, DATE1, PREV_CLOSE, OPEN_PRICE, HIGH_PRICE, LOW_PRICE, "
            + "LAST_PRICE, CLOSE_PRICE, AVG_PRICE, TTL_TRD_QNTY, TURNOVER_LACS, NO_OF_TRADES, DELIV_QTY, DELIV_PER";
    private static final String RELIANCE_EQ = "RELIANCE, EQ, 02-Jan-2026, 1215.30, 1216.00, 1240.85, 1212.40, "
            + "1238.00, 1237.85, 1229.41, 9348123, 114926.79, 254821, 4567891, 48.86";

    @Mock
    private DailyEquityDataRepository dailyEquityDataRepository;

    private EquityService service;
    private File testFolder;

    @BeforeEach
    void setUp(@TempDir File tempDir) {
        testFolder = tempDir;
        service = new EquityService(tempDir.getAbsolutePath(), dailyEquityDataRepository);
    }

    @Test
    void shouldMapAllColumnsOfEqRow() throws IOException {
        createCsvFile("sec_bhavdata_full_02012026.csv", HEADER, RELIANCE_EQ);

        service.importDailyEquityData();

        DailyEquityData row = captureSavedRows().getFirst();
        assertThat(row.getId().getSymbol()).isEqualTo("RELIANCE");
        assertThat(row.getId().getDate()).isEqualTo(LocalDate.of(2026, 1, 2));
        assertThat(row).extracting(
                        DailyEquityData::getPreviousClose,
                        DailyEquityData::getOpenPrice,
                        DailyEquityData::getHighPrice,
                        DailyEquityData::getLowPrice,
                        DailyEquityData::getLastPrice,
                        DailyEquityData::getClosePrice,
                        DailyEquityData::getAveragePrice,
                        DailyEquityData::getTotalTradedQuantity,
                        DailyEquityData::getTurnover,
                        DailyEquityData::getNumberOfTrades,
                        DailyEquityData::getDeliveryQuantity,
                        DailyEquityData::getDeliveryPercentage)
                .containsExactly(
                        new BigDecimal("1215.30"),
                        new BigDecimal("1216.00"),
                        new BigDecimal("1240.85"),
                        new BigDecimal("1212.40"),
                        new BigDecimal("1238.00"),
                        new BigDecimal("1237.85"),
                        new BigDecimal("1229.41"),
                        9_348_123L,
                        11_492_679_000L,
                        254_821L,
                        4_567_891L,
                        new BigDecimal("48.86"));
    }

    @Test
    void shouldImportOnlyEqSeriesRows() throws IOException {
        createCsvFile("sec_bhavdata_full_02012026.csv", HEADER,
                RELIANCE_EQ,
                "RELIANCE, BE, 02-Jan-2026, 1215.30, 1216.00, 1240.85, 1212.40, 1238.00, 1237.85, 1229.41, 10, 0.12, 2, -, -",
                "GOLDBEES, ETF, 02-Jan-2026, 65.10, 65.20, 65.50, 65.00, 65.40, 65.35, 65.30, 100, 0.07, 5, 100, 100.00");

        service.importDailyEquityData();

        assertThat(captureSavedRows()).extracting(r -> r.getId().getSymbol()).containsExactly("RELIANCE");
    }

    @Test
    void shouldStoreMissingDeliveryValuesAsNull() throws IOException {
        createCsvFile("sec_bhavdata_full_02012026.csv", HEADER,
                "NEWLIST, EQ, 02-Jan-2026, 100.00, 101.00, 105.00, 99.00, 104.00, 104.50, 102.75, 5000, 5.14, 120, -, -");

        service.importDailyEquityData();

        DailyEquityData row = captureSavedRows().getFirst();
        assertThat(row.getDeliveryQuantity()).isNull();
        assertThat(row.getDeliveryPercentage()).isNull();
    }

    @Test
    void shouldParseUppercaseMonthInDate() throws IOException {
        createCsvFile("sec_bhavdata_full_02012026.csv", HEADER, RELIANCE_EQ.replace("02-Jan-2026", "02-JAN-2026"));

        service.importDailyEquityData();

        assertThat(captureSavedRows().getFirst().getId().getDate()).isEqualTo(LocalDate.of(2026, 1, 2));
    }

    @Test
    void shouldSkipRowsWithImpossibleCalendarDates() throws IOException {
        createCsvFile("sec_bhavdata_full_02012026.csv", HEADER,
                RELIANCE_EQ,
                RELIANCE_EQ.replace("RELIANCE", "FEB31").replace("02-Jan-2026", "31-Feb-2026"),
                RELIANCE_EQ.replace("RELIANCE", "APR31").replace("02-Jan-2026", "31-APR-2026"),
                RELIANCE_EQ.replace("RELIANCE", "FEB29").replace("02-Jan-2026", "29-Feb-2027"),
                RELIANCE_EQ.replace("RELIANCE", "LEAPDAY").replace("02-Jan-2026", "29-Feb-2028"));

        service.importDailyEquityData();

        assertThat(captureSavedRows())
                .extracting(r -> r.getId().getSymbol(), r -> r.getId().getDate())
                .containsExactly(
                        tuple("RELIANCE", LocalDate.of(2026, 1, 2)),
                        tuple("LEAPDAY", LocalDate.of(2028, 2, 29)));
    }

    @Test
    void shouldSkipMalformedRowsAndKeepValidOnes() throws IOException {
        createCsvFile("sec_bhavdata_full_02012026.csv", HEADER,
                RELIANCE_EQ,
                "BADDATE, EQ, 2026-01-02, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1",
                "BADNUMBER, EQ, 02-Jan-2026, abc, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1",
                "TOOFEW, EQ, 02-Jan-2026",
                // Extra empty field before the delivery columns would shift DELIV_QTY into DELIV_PER.
                "TOOMANY, EQ, 02-Jan-2026, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, , 4567891, 48.86",
                RELIANCE_EQ.replace("RELIANCE", "TRAILING") + ",");

        service.importDailyEquityData();

        assertThat(captureSavedRows()).extracting(r -> r.getId().getSymbol()).containsExactly("RELIANCE");
    }

    @Test
    void shouldNotSaveWhenHeadersDoNotMatch() throws IOException {
        createCsvFile("sec_bhavdata_full_02012026.csv", HEADER.replace("TURNOVER_LACS", "TURNOVER"), RELIANCE_EQ);

        service.importDailyEquityData();

        verify(dailyEquityDataRepository, never()).saveAll(anyList());
    }

    @Test
    void shouldNotSaveWhenFileHasNoEqRows() throws IOException {
        createCsvFile("sec_bhavdata_full_02012026.csv", HEADER,
                "RELIANCE, BE, 02-Jan-2026, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, -, -");

        service.importDailyEquityData();

        verify(dailyEquityDataRepository, never()).saveAll(anyList());
    }

    @Test
    void shouldNotSaveWhenFolderHasNoCsvFiles() {
        CompletableFuture<Void> result = service.importDailyEquityData();

        verify(dailyEquityDataRepository, never()).saveAll(anyList());
        assertThat(result).as("import future").isCompletedWithValue(null);
    }

    @Test
    void shouldContinueWithNextFileWhenSaveFails() throws IOException {
        createCsvFile("sec_bhavdata_full_02012026.csv", HEADER, RELIANCE_EQ);
        createCsvFile("sec_bhavdata_full_05012026.csv", HEADER, RELIANCE_EQ.replace("02-Jan-2026", "05-Jan-2026"));
        when(dailyEquityDataRepository.saveAll(anyList()))
                .thenThrow(new RuntimeException("DB down"))
                .thenReturn(List.of());

        CompletableFuture<Void> result = service.importDailyEquityData();

        verify(dailyEquityDataRepository, times(2)).saveAll(anyList());
        assertThat(result).as("import future after a per-file failure").isCompletedWithValue(null);
    }

    @Test
    void shouldThrowWhenFolderDoesNotExist() {
        assertThatThrownBy(() -> new EquityService("no-such-folder", dailyEquityDataRepository))
                .isInstanceOf(IllegalStateException.class);
    }

    @SuppressWarnings("unchecked")
    private List<DailyEquityData> captureSavedRows() {
        ArgumentCaptor<List<DailyEquityData>> captor = ArgumentCaptor.forClass(List.class);
        verify(dailyEquityDataRepository).saveAll(captor.capture());
        return captor.getValue();
    }

    private void createCsvFile(String fileName, String header, String... rows) throws IOException {
        try (FileWriter writer = new FileWriter(new File(testFolder, fileName))) {
            writer.write(header);
            writer.write(System.lineSeparator());
            for (String row : rows) {
                writer.write(row);
                writer.write(System.lineSeparator());
            }
        }
    }
}
