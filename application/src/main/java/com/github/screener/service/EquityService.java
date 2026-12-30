package com.github.screener.service;

import com.github.screener.entity.DailyEquityData;
import com.github.screener.repository.DailyEquityDataRepository;
import com.github.screener.service.csv.CsvHeaderValidator;
import com.github.screener.service.csv.CsvTypeConverter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.io.*;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

@Service
public class EquityService {

    private static final Logger logger = LoggerFactory.getLogger(EquityService.class);
    private static final String EQUITY_SERIES = "EQ";
    private static final BigDecimal RUPEES_PER_LAKH = BigDecimal.valueOf(100_000);
    private static final DateTimeFormatter EQUITY_DATE_FORMATTER = new DateTimeFormatterBuilder()
            .parseCaseInsensitive()
            .appendPattern("dd-MMM-uuuu")
            .toFormatter(Locale.ENGLISH)
            .withResolverStyle(ResolverStyle.STRICT);

    private static final String[] EXPECTED_HEADERS = {
            "SYMBOL",           // 0
            "SERIES",           // 1
            "DATE1",            // 2
            "PREV_CLOSE",       // 3
            "OPEN_PRICE",       // 4
            "HIGH_PRICE",       // 5
            "LOW_PRICE",        // 6
            "LAST_PRICE",       // 7
            "CLOSE_PRICE",      // 8
            "AVG_PRICE",        // 9
            "TTL_TRD_QNTY",     // 10
            "TURNOVER_LACS",    // 11
            "NO_OF_TRADES",     // 12
            "DELIV_QTY",        // 13
            "DELIV_PER"         // 14
    };

    private final DailyEquityDataRepository dailyEquityDataRepository;
    private final CsvHeaderValidator csvHeaderValidator;
    private final File folder;

    public EquityService(@Value("${stock-analysis.config.daily-equity.folder-path}") String folderPath,
                         DailyEquityDataRepository dailyEquityDataRepository) {
        this.dailyEquityDataRepository = dailyEquityDataRepository;
        this.csvHeaderValidator = new CsvHeaderValidator(EXPECTED_HEADERS);

        folder = new File(folderPath);
        if (!folder.isDirectory()) {
            throw new IllegalStateException("Equity folder not found at path: " + folder.getAbsolutePath());
        }
    }

    // Returns a future so callers can wait for completion. Spring puts an exception escaping a
    // CompletableFuture-returning @Async method into the future rather than the uncaught-exception
    // handler, and the controller discards it, so failures are logged here.
    @Async
    public CompletableFuture<Void> importDailyEquityData() {
        try {
            importFiles();
            return CompletableFuture.completedFuture(null);
        } catch (RuntimeException e) {
            logger.error("Daily equity data import failed for folder: {}", folder.getAbsolutePath(), e);
            return CompletableFuture.failedFuture(e);
        }
    }

    private void importFiles() {
        File[] csvFiles = folder.listFiles((_, name) -> name.endsWith(".csv"));
        if (csvFiles == null || csvFiles.length == 0) {
            logger.warn("No CSV files found in folder: {}", folder.getAbsolutePath());
            return;
        }

        for (File csvFile : csvFiles) {
            try {
                importFile(csvFile);
            } catch (Exception e) {
                logger.error("Error importing file: {}", csvFile.getName(), e);
            }
        }
    }

    private void importFile(File csvFile) throws IOException {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(csvFile), StandardCharsets.UTF_8))) {
            String headerLine = reader.readLine();
            if (headerLine == null) {
                logger.warn("CSV file is empty: {}", csvFile.getName());
                return;
            }

            if (!csvHeaderValidator.validateHeaders(headerLine, csvFile.getName())) {
                return;
            }

            List<DailyEquityData> entities = new ArrayList<>();
            String line;
            int lineNumber = 1;
            while ((line = reader.readLine()) != null) {
                lineNumber++;
                DailyEquityData entity = parseLine(line, lineNumber, csvFile.getName());
                if (entity != null) {
                    entities.add(entity);
                }
            }

            if (entities.isEmpty()) {
                logger.warn("No valid {} records found in file: {}", EQUITY_SERIES, csvFile.getName());
                return;
            }

            dailyEquityDataRepository.saveAll(entities);
            logger.info("Completed import from file: {} - Total lines: {}, Parsed and saved: {}",
                    csvFile.getName(), lineNumber - 1, entities.size());
        }
    }

    private DailyEquityData parseLine(String line, int lineNumber, String fileName) {
        String[] tokens = line.split(",", -1);
        if (tokens.length != EXPECTED_HEADERS.length) {
            logger.debug("CSV line {} in file {} has wrong column count (expected {}, got {})",
                    lineNumber, fileName, EXPECTED_HEADERS.length, tokens.length);
            return null;
        }

        String symbol = tokens[0].trim();
        if (symbol.isEmpty() || !EQUITY_SERIES.equals(tokens[1].trim())) {
            return null;
        }

        try {
            LocalDate date = LocalDate.parse(tokens[2].trim(), EQUITY_DATE_FORMATTER);
            return DailyEquityData.builder()
                    .withId(new DailyEquityData.DailyEquityDataId(symbol, date))
                    .withPreviousClose(CsvTypeConverter.toBigDecimal(tokens[3]))
                    .withOpenPrice(CsvTypeConverter.toBigDecimal(tokens[4]))
                    .withHighPrice(CsvTypeConverter.toBigDecimal(tokens[5]))
                    .withLowPrice(CsvTypeConverter.toBigDecimal(tokens[6]))
                    .withLastPrice(CsvTypeConverter.toBigDecimal(tokens[7]))
                    .withClosePrice(CsvTypeConverter.toBigDecimal(tokens[8]))
                    .withAveragePrice(CsvTypeConverter.toBigDecimal(tokens[9]))
                    .withTotalTradedQuantity(CsvTypeConverter.toLong(tokens[10]))
                    .withTurnover(lakhsToRupees(tokens[11]))
                    .withNumberOfTrades(CsvTypeConverter.toLong(tokens[12]))
                    .withDeliveryQuantity(CsvTypeConverter.isNullOrEmptyOrDash(tokens[13])
                            ? null : CsvTypeConverter.toLong(tokens[13]))
                    .withDeliveryPercentage(CsvTypeConverter.isNullOrEmptyOrDash(tokens[14])
                            ? null : CsvTypeConverter.toBigDecimal(tokens[14]))
                    .build();
        } catch (RuntimeException e) {
            logger.debug("Error parsing line {} in file {}: {}", lineNumber, fileName, e.getMessage());
            return null;
        }
    }

    private Long lakhsToRupees(String turnoverLakhs) {
        return CsvTypeConverter.toBigDecimal(turnoverLakhs)
                .multiply(RUPEES_PER_LAKH)
                .setScale(0, RoundingMode.HALF_UP)
                .longValueExact();
    }
}
