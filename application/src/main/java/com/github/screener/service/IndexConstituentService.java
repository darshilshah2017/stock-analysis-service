package com.github.screener.service;

import com.github.screener.entity.IndexConstituent;
import com.github.screener.entity.MarketIndex;
import com.github.screener.repository.IndexConstituentRepository;
import com.github.screener.repository.MarketIndexRepository;
import com.github.screener.service.csv.CsvHeaderValidator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
public class IndexConstituentService {

    private static final Logger logger = LoggerFactory.getLogger(IndexConstituentService.class);
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final int MAX_SYMBOL_LENGTH = 20;
    private static final int MAX_COMPANY_NAME_LENGTH = 200;
    private static final int MAX_INDUSTRY_LENGTH = 100;
    private static final int MAX_ISIN_LENGTH = 12;
    private static final double MAX_REMOVED_SHARE = 0.5;
    private static final Pattern FILE_NAME_PATTERN = Pattern.compile("^ind_(.+)list\\.csv$", Pattern.CASE_INSENSITIVE);

    private static final String[] EXPECTED_HEADERS = {
            "Company Name",     // 0
            "Industry",         // 1
            "Symbol",           // 2
            "Series",           // 3
            "ISIN Code"         // 4
    };

    private final Map<String, String> fileIndexKeys;
    private final IndexConstituentRepository indexConstituentRepository;
    private final MarketIndexRepository marketIndexRepository;
    private final TransactionTemplate transactionTemplate;
    private final CsvHeaderValidator csvHeaderValidator;
    private final File folder;

    public IndexConstituentService(@Value("${stock-analysis.config.index-constituents.folder-path}") String folderPath,
                                   @Value("#{${stock-analysis.config.index-constituents.file-index-names:{:}}}")
                                   Map<String, String> fileIndexNames,
                                   IndexConstituentRepository indexConstituentRepository,
                                   MarketIndexRepository marketIndexRepository,
                                   TransactionTemplate transactionTemplate) {
        this.fileIndexKeys = fileIndexNames.entrySet().stream()
                .collect(Collectors.toMap(entry -> normalize(entry.getKey()), entry -> normalize(entry.getValue())));
        this.indexConstituentRepository = indexConstituentRepository;
        this.marketIndexRepository = marketIndexRepository;
        this.transactionTemplate = transactionTemplate;
        this.csvHeaderValidator = new CsvHeaderValidator(EXPECTED_HEADERS);

        folder = new File(folderPath);
        if (!folder.isDirectory()) {
            throw new IllegalStateException("Index constituents folder not found at path: " + folder.getAbsolutePath());
        }
    }

    // Returns a future so callers can wait for completion. Spring puts an exception escaping a
    // CompletableFuture-returning @Async method into the future rather than the uncaught-exception
    // handler, and the controller discards it, so failures are logged here.
    @Async
    public CompletableFuture<Void> importIndexConstituents() {
        try {
            importFiles();
            return CompletableFuture.completedFuture(null);
        } catch (RuntimeException e) {
            logger.error("Index constituent import failed for folder: {}", folder.getAbsolutePath(), e);
            return CompletableFuture.failedFuture(e);
        }
    }

    private void importFiles() {
        File[] csvFiles = folder.listFiles((_, name) -> name.endsWith(".csv"));
        if (csvFiles == null || csvFiles.length == 0) {
            logger.warn("No CSV files found in folder: {}", folder.getAbsolutePath());
            return;
        }

        Map<String, Integer> indexIdByKey = indexIdsByNormalizedName();
        for (File csvFile : csvFiles) {
            try {
                importFile(csvFile, indexIdByKey);
            } catch (Exception e) {
                logger.error("Error importing file: {}", csvFile.getName(), e);
            }
        }
    }

    private void importFile(File csvFile, Map<String, Integer> indexIdByKey) {
        Matcher fileName = FILE_NAME_PATTERN.matcher(csvFile.getName());
        if (!fileName.matches()) {
            logger.warn("Skipping {}: expected an NSE constituent file named ind_<index>list.csv", csvFile.getName());
            return;
        }
        String fileIndexName = fileName.group(1);
        String fileKey = normalize(fileIndexName);
        boolean configured = fileIndexKeys.containsKey(fileKey);
        Integer indexId = indexIdByKey.get(fileIndexKeys.getOrDefault(fileKey, fileKey));
        if (indexId == null) {
            if (configured) {
                logger.error("Skipping {}: configured index name for '{}' does not match a single index in "
                        + "stock_analysis.index", csvFile.getName(), fileIndexName);
            } else {
                logger.warn("Skipping {}: no single index in stock_analysis.index matches '{}'",
                        csvFile.getName(), fileIndexName);
            }
            return;
        }

        Optional<SyncResult> result = Objects.requireNonNull(
                transactionTemplate.execute(_ -> lockAndSyncFile(csvFile, indexId)));
        result.ifPresent(sync -> logger.info(
                "Completed constituent import from file: {} - Members: {}, Added: {}, Removed: {}",
                csvFile.getName(), sync.members(), sync.added(), sync.removed()));
    }

    // The lock is taken before the file is read so concurrent imports of the same index are serialized
    // end to end and the second one parses, reads and writes only after the first has committed. The import
    // date is read after the lock so a run that waited across midnight dates its changes when it writes them.
    private Optional<SyncResult> lockAndSyncFile(File csvFile, Integer indexId) {
        indexConstituentRepository.lockMembershipOfIndex(indexId);
        LocalDate today = LocalDate.now(IST);
        try {
            return readMembers(csvFile).map(members -> syncMembership(indexId, members, today));
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read constituent file " + csvFile.getName(), e);
        }
    }

    private Optional<Map<String, Member>> readMembers(File csvFile) throws IOException {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(csvFile), StandardCharsets.UTF_8))) {
            String headerLine = reader.readLine();
            if (headerLine == null) {
                logger.warn("CSV file is empty: {}", csvFile.getName());
                return Optional.empty();
            }

            if (!csvHeaderValidator.validateHeaders(headerLine, csvFile.getName())) {
                return Optional.empty();
            }

            Map<String, Member> members = new LinkedHashMap<>();
            int invalidLines = 0;
            String line;
            while ((line = reader.readLine()) != null) {
                String[] tokens = line.split(",", -1);
                Member member = parseMember(tokens);
                if (member == null) {
                    invalidLines++;
                    logger.error("Invalid constituent line in file {}: {}", csvFile.getName(), line);
                    continue;
                }
                if (members.putIfAbsent(member.symbol(), member) != null) {
                    logger.warn("Duplicate symbol {} in file {}: keeping the first occurrence, ignoring: {}",
                            member.symbol(), csvFile.getName(), line);
                }
            }

            if (invalidLines > 0 || members.isEmpty()) {
                logger.error("Leaving membership unchanged for file {} - Members: {}, Invalid lines: {}",
                        csvFile.getName(), members.size(), invalidLines);
                return Optional.empty();
            }
            return Optional.of(members);
        }
    }

    private SyncResult syncMembership(Integer indexId, Map<String, Member> members, LocalDate today) {
        List<IndexConstituent> current = indexConstituentRepository.findByIdIndexIdAndValidToIsNull(indexId);
        List<IndexConstituent> dropped = current.stream()
                .filter(constituent -> !members.containsKey(constituent.getId().getSymbol()))
                .toList();
        if (dropped.size() > current.size() * MAX_REMOVED_SHARE) {
            throw new IllegalStateException(String.format(
                    "Refusing to close %d of %d current members of index %d; the file looks truncated",
                    dropped.size(), current.size(), indexId));
        }

        Set<String> currentSymbols = new HashSet<>();
        current.forEach(constituent -> currentSymbols.add(constituent.getId().getSymbol()));
        int removed = 0;
        for (IndexConstituent constituent : dropped) {
            // A membership opened today and dropped the same day never really existed; ic_valid_to must be after ic_valid_from.
            if (constituent.getId().getValidFrom().equals(today)) {
                indexConstituentRepository.delete(constituent);
            } else {
                constituent.close(today);
                indexConstituentRepository.save(constituent);
            }
            removed++;
        }

        int added = 0;
        for (Member member : members.values()) {
            if (!currentSymbols.contains(member.symbol())) {
                indexConstituentRepository.save(new IndexConstituent(indexId, member.symbol(), today,
                        member.companyName(), member.industry(), member.isin()));
                added++;
            }
        }
        return new SyncResult(members.size(), added, removed);
    }

    private static Member parseMember(String[] tokens) {
        if (tokens.length != EXPECTED_HEADERS.length) {
            return null;
        }
        String companyName = tokens[0].trim();
        String industry = tokens[1].trim();
        String symbol = tokens[2].trim();
        String series = tokens[3].trim();
        String isin = tokens[4].trim().toUpperCase(Locale.ROOT);
        if (companyName.isEmpty() || industry.isEmpty() || symbol.isEmpty() || series.isEmpty() || isin.isEmpty()
                || companyName.length() > MAX_COMPANY_NAME_LENGTH || industry.length() > MAX_INDUSTRY_LENGTH
                || symbol.length() > MAX_SYMBOL_LENGTH || isin.length() > MAX_ISIN_LENGTH) {
            return null;
        }
        return new Member(symbol, companyName, industry, isin);
    }

    private Map<String, Integer> indexIdsByNormalizedName() {
        Map<String, Integer> indexIdByKey = new HashMap<>();
        Set<String> ambiguous = new HashSet<>();
        for (MarketIndex index : marketIndexRepository.findAll()) {
            String key = normalize(index.getIndexName());
            if (indexIdByKey.putIfAbsent(key, index.getIndexId()) != null) {
                ambiguous.add(key);
            }
        }
        ambiguous.forEach(indexIdByKey::remove);
        return indexIdByKey;
    }

    private static String normalize(String name) {
        return name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private record Member(String symbol, String companyName, String industry, String isin) {
    }

    private record SyncResult(int members, int added, int removed) {
    }
}
