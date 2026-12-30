package com.github.screener.service;

import com.github.screener.entity.IndexConstituent;
import com.github.screener.entity.MarketIndex;
import com.github.screener.repository.IndexConstituentRepository;
import com.github.screener.repository.MarketIndexRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class IndexConstituentServiceTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private static final String HEADER = "Company Name,Industry,Symbol,Series,ISIN Code";
    private static final int NIFTY_IT = 15;
    private static final int NIFTY_50 = 1;
    private static final int NIFTY_FINANCIAL_SERVICES = 2;
    private static final Map<String, String> FILE_INDEX_NAMES = Map.of(
            "niftyfinance", "Nifty Financial Services", "niftyhealthcare", "Nifty Healthcare Index");
    private static final String INFY = "INFY";
    private static final String TCS = "TCS";
    private static final String WIPRO = "WIPRO";
    private static final String HCLTECH = "HCLTECH";
    private static final String TECH_INDUSTRY = "Information Technology";
    private static final String SAMPLE_ISIN = "INE000A01010";

    @Mock
    private IndexConstituentRepository indexConstituentRepository;
    @Mock
    private MarketIndexRepository marketIndexRepository;
    @Mock
    private PlatformTransactionManager transactionManager;

    private IndexConstituentService service;
    private File folder;
    private LocalDate today;

    @BeforeEach
    void setUp(@TempDir File tempDir) {
        folder = tempDir;
        today = LocalDate.now(IST);
        service = new IndexConstituentService(tempDir.getAbsolutePath(), FILE_INDEX_NAMES, indexConstituentRepository,
                marketIndexRepository, new TransactionTemplate(transactionManager));
    }

    @Test
    void shouldOpenMembershipsFromTodayWhenConstituentsAreNew() throws IOException {
        givenIndexes();
        when(indexConstituentRepository.findByIdIndexIdAndValidToIsNull(NIFTY_IT)).thenReturn(List.of());
        writeCsv("ind_niftyitlist.csv", row(INFY), row(TCS));

        service.importIndexConstituents();

        assertThat(captureSavedConstituents())
                .as("memberships opened for the two new constituents")
                .extracting(c -> c.getId().getIndexId(), c -> c.getId().getSymbol(), c -> c.getId().getValidFrom(),
                        IndexConstituent::getValidTo)
                .containsExactly(tuple(NIFTY_IT, INFY, today, null), tuple(NIFTY_IT, TCS, today, null));
    }

    @Test
    void shouldLockIndexBeforeReadingOpenMembershipWhenFileIsImported() throws IOException {
        givenIndexes();
        when(indexConstituentRepository.findByIdIndexIdAndValidToIsNull(NIFTY_IT)).thenReturn(List.of());
        writeCsv("ind_niftyitlist.csv", row(INFY));

        service.importIndexConstituents();

        InOrder order = inOrder(transactionManager, indexConstituentRepository);
        order.verify(transactionManager).getTransaction(any());
        order.verify(indexConstituentRepository).lockMembershipOfIndex(NIFTY_IT);
        order.verify(indexConstituentRepository).findByIdIndexIdAndValidToIsNull(NIFTY_IT);
        order.verify(indexConstituentRepository).save(any(IndexConstituent.class));
        order.verify(transactionManager).commit(any());
    }

    @Test
    void shouldCloseDroppedMembershipAndDeleteOneOpenedTodayWhenSymbolsLeaveTheFile() throws IOException {
        givenIndexes();
        IndexConstituent longStanding = constituent(TCS, today.minusMonths(6));
        IndexConstituent openedToday = constituent(WIPRO, today);
        IndexConstituent unchanged = constituent(INFY, today.minusYears(1));
        IndexConstituent alsoUnchanged = constituent(HCLTECH, today.minusYears(1));
        when(indexConstituentRepository.findByIdIndexIdAndValidToIsNull(NIFTY_IT))
                .thenReturn(List.of(longStanding, openedToday, unchanged, alsoUnchanged));
        writeCsv("ind_niftyitlist.csv", row(INFY), row(HCLTECH));

        service.importIndexConstituents();

        assertThat(longStanding.getValidTo()).as("long-standing member closed today").isEqualTo(today);
        verify(indexConstituentRepository).save(longStanding);
        verify(indexConstituentRepository).delete(openedToday);
        assertThat(unchanged.getValidTo()).as("member still in the file stays open").isNull();
        verify(indexConstituentRepository, never()).save(unchanged);
    }

    @Test
    void shouldRefuseToCloseMembershipWhenFileDropsMoreThanHalfOfCurrentMembers() throws IOException {
        givenIndexes();
        IndexConstituent first = constituent(INFY, today.minusYears(1));
        IndexConstituent second = constituent(TCS, today.minusYears(1));
        IndexConstituent third = constituent(WIPRO, today.minusYears(1));
        when(indexConstituentRepository.findByIdIndexIdAndValidToIsNull(NIFTY_IT))
                .thenReturn(List.of(first, second, third));
        writeCsv("ind_niftyitlist.csv", row(INFY));

        service.importIndexConstituents();

        assertThat(List.of(first, second, third))
                .as("no membership closed by a file that looks truncated")
                .allSatisfy(member -> assertThat(member.getValidTo()).isNull());
        verify(indexConstituentRepository, never()).save(any());
        verify(indexConstituentRepository, never()).delete(any());
    }

    @Test
    void shouldLeaveMembershipUntouchedWhenFileHasAnInvalidLine() throws IOException {
        givenIndexes();
        writeCsv("ind_niftyitlist.csv", row(INFY), "Broken, Ltd.,Information Technology,TCS,EQ,INE467B01029");

        service.importIndexConstituents();

        verify(indexConstituentRepository).lockMembershipOfIndex(NIFTY_IT);
        verify(indexConstituentRepository, never()).findByIdIndexIdAndValidToIsNull(any());
        verify(indexConstituentRepository, never()).save(any());
    }

    @Test
    void shouldStoreCompanyNameIndustryAndIsinWhenFileIsImported() throws IOException {
        givenIndexes();
        when(indexConstituentRepository.findByIdIndexIdAndValidToIsNull(NIFTY_IT)).thenReturn(List.of());
        writeCsv("ind_niftyitlist.csv", "Tata Consultancy Services Ltd.,Information Technology,TCS,EQ,ine467b01029");

        service.importIndexConstituents();

        assertThat(captureSavedConstituents())
                .as("details stored from the file, ISIN upper-cased")
                .extracting(c -> c.getId().getSymbol(), IndexConstituent::getCompanyName,
                        IndexConstituent::getIndustry, IndexConstituent::getIsin)
                .containsExactly(tuple(TCS, "Tata Consultancy Services Ltd.", TECH_INDUSTRY, "INE467B01029"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            " ,Information Technology,TCS,EQ,INE467B01029",
            "Tata Consultancy Services Ltd., ,TCS,EQ,INE467B01029",
            "Tata Consultancy Services Ltd.,Information Technology,TCS,,INE467B01029",
            "Tata Consultancy Services Ltd.,Information Technology,TCS, ,INE467B01029",
            "Tata Consultancy Services Ltd.,Information Technology,TCS,EQ, "})
    void shouldLeaveMembershipUntouchedWhenCompanyNameIndustrySeriesOrIsinIsBlank(String invalidRow) throws IOException {
        givenIndexes();
        writeCsv("ind_niftyitlist.csv", row(INFY), invalidRow);

        service.importIndexConstituents();

        verify(indexConstituentRepository, never()).findByIdIndexIdAndValidToIsNull(any());
        verify(indexConstituentRepository, never()).save(any());
    }

    @Test
    void shouldLeaveMembershipUntouchedWhenFileHasNoConstituents() throws IOException {
        givenIndexes();
        writeCsv("ind_niftyitlist.csv");

        service.importIndexConstituents();

        verify(indexConstituentRepository, never()).findByIdIndexIdAndValidToIsNull(any());
    }

    @Test
    void shouldKeepFirstOccurrenceWhenSymbolIsDuplicatedInFile() throws IOException {
        givenIndexes();
        when(indexConstituentRepository.findByIdIndexIdAndValidToIsNull(NIFTY_IT)).thenReturn(List.of());
        writeCsv("ind_niftyitlist.csv",
                "First Name Ltd.,Information Technology,TCS,EQ,INE467B01029",
                "Second Name Ltd.,Information Technology,TCS,EQ,INE467B01029");

        service.importIndexConstituents();

        assertThat(captureSavedConstituents())
                .as("only the first occurrence of the duplicated symbol is saved")
                .extracting(c -> c.getId().getSymbol(), IndexConstituent::getCompanyName)
                .containsExactly(tuple(TCS, "First Name Ltd."));
    }

    @Test
    void shouldUseConfiguredIndexNameWhenFileNameDiffersFromIndexName() throws IOException {
        givenIndexes();
        when(indexConstituentRepository.findByIdIndexIdAndValidToIsNull(NIFTY_FINANCIAL_SERVICES))
                .thenReturn(List.of());
        writeCsv("ind_niftyfinancelist.csv", row(INFY));

        service.importIndexConstituents();

        assertThat(captureSavedConstituents())
                .as("membership saved against the configured index")
                .extracting(c -> c.getId().getIndexId(), c -> c.getId().getSymbol())
                .containsExactly(tuple(NIFTY_FINANCIAL_SERVICES, INFY));
    }

    @Test
    void shouldSkipFileWhenConfiguredIndexNameIsNotInIndexTable() throws IOException {
        givenIndexes();
        writeCsv("ind_niftyhealthcarelist.csv", row(INFY));

        service.importIndexConstituents();

        verifyNoInteractions(indexConstituentRepository);
    }

    @Test
    void shouldSkipFilesWhenTheyDoNotMapToExactlyOneIndex() throws IOException {
        givenIndexes();
        writeCsv("ind_niftyunknownlist.csv", row(INFY));
        writeCsv("constituents.csv", row(INFY));

        service.importIndexConstituents();

        verifyNoInteractions(indexConstituentRepository);
    }

    @Test
    void shouldSkipFileWhenNormalizedIndexNameIsAmbiguous() throws IOException {
        when(marketIndexRepository.findAll()).thenReturn(List.of(
                MarketIndex.builder().withIndexId(1).withIndexName("Nifty IT").build(),
                MarketIndex.builder().withIndexId(2).withIndexName("NIFTY-IT").build()));
        writeCsv("ind_niftyitlist.csv", row(INFY));

        service.importIndexConstituents();

        verifyNoInteractions(indexConstituentRepository);
    }

    @Test
    void shouldReturnFailedFutureWhenIndexLookupFails() throws IOException {
        IllegalStateException failure = new IllegalStateException("database unavailable");
        when(marketIndexRepository.findAll()).thenThrow(failure);
        writeCsv("ind_niftyitlist.csv", row(INFY));

        CompletableFuture<Void> result = service.importIndexConstituents();

        assertThat(result).as("import future").isCompletedExceptionally();
        assertThatThrownBy(result::join).hasCause(failure);
        verifyNoInteractions(indexConstituentRepository);
    }

    @Test
    void shouldReturnCompletedFutureWhenFolderHasNoCsvFiles() {
        CompletableFuture<Void> result = service.importIndexConstituents();

        assertThat(result).as("import future").isCompletedWithValue(null);
        verifyNoInteractions(marketIndexRepository, indexConstituentRepository);
    }

    @Test
    void shouldThrowWhenFolderDoesNotExist() {
        TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);

        assertThatThrownBy(() -> new IndexConstituentService("no-such-folder", FILE_INDEX_NAMES,
                indexConstituentRepository, marketIndexRepository, transactionTemplate))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Index constituents folder not found");
    }

    private void givenIndexes() {
        when(marketIndexRepository.findAll()).thenReturn(List.of(
                MarketIndex.builder().withIndexId(NIFTY_IT).withIndexName("Nifty IT").build(),
                MarketIndex.builder().withIndexId(NIFTY_50).withIndexName("Nifty 50").build(),
                MarketIndex.builder().withIndexId(NIFTY_FINANCIAL_SERVICES).withIndexName("Nifty Financial Services")
                        .build()));
    }

    private static IndexConstituent constituent(String symbol, LocalDate validFrom) {
        return new IndexConstituent(NIFTY_IT, symbol, validFrom, symbol + " Ltd.", TECH_INDUSTRY, SAMPLE_ISIN);
    }

    private static String row(String symbol) {
        return symbol + " Ltd.," + TECH_INDUSTRY + "," + symbol + ",EQ," + SAMPLE_ISIN;
    }

    private List<IndexConstituent> captureSavedConstituents() {
        ArgumentCaptor<IndexConstituent> captor = ArgumentCaptor.forClass(IndexConstituent.class);
        verify(indexConstituentRepository, atLeastOnce()).save(captor.capture());
        return new ArrayList<>(captor.getAllValues());
    }

    private void writeCsv(String fileName, String... rows) throws IOException {
        Files.writeString(new File(folder, fileName).toPath(),
                HEADER + System.lineSeparator() + String.join(System.lineSeparator(), rows) + System.lineSeparator());
    }
}
