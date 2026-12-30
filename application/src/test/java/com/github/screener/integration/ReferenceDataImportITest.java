package com.github.screener.integration;

import com.github.screener.entity.IndexConstituent;
import com.github.screener.integration.testcontainers.postgres.PostgresTestContainerContextCustomizerFactory.PostgresTestContainer;
import com.github.screener.repository.IndexConstituentRepository;
import com.github.screener.repository.MarketIndexRepository;
import com.github.screener.service.IndexConstituentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@PostgresTestContainer
@ActiveProfiles("test")
class ReferenceDataImportITest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final String NIFTY_IT = "Nifty IT";
    private static final String NIFTY_50 = "Nifty 50";
    private static final String NIFTY_FINANCIAL_SERVICES = "Nifty Financial Services";
    private static final String TECH_INDUSTRY = "Information Technology";

    @Autowired
    private IndexConstituentService indexConstituentService;
    @Autowired
    private IndexConstituentRepository indexConstituentRepository;
    @Autowired
    private MarketIndexRepository marketIndexRepository;

    @BeforeEach
    void setUp() {
        indexConstituentRepository.deleteAll();
    }

    @Test
    void shouldImportMembershipAndDetailsWhenFixtureFilesAreImported() {
        importAndAwaitCompletion();

        assertThat(activeMembers(NIFTY_IT))
                .as("Nifty IT members")
                .containsExactlyInAnyOrder("HCLTECH", "INFY", "TCS", "WIPRO");
        assertThat(activeMembers(NIFTY_50))
                .as("Nifty 50 members")
                .containsExactlyInAnyOrder("HDFCBANK", "INFY", "RELIANCE", "TCS");
        IndexConstituent reliance = indexConstituentRepository
                .findByIdIndexIdAndValidToIsNull(marketIndexRepository.findIndexIdByIndexName(NIFTY_50)).stream()
                .filter(c -> c.getId().getSymbol().equals("RELIANCE"))
                .findFirst()
                .orElseThrow();
        assertThat(reliance)
                .as("stored details of RELIANCE in Nifty 50")
                .extracting(IndexConstituent::getCompanyName, IndexConstituent::getIndustry,
                        IndexConstituent::getIsin)
                .containsExactly("Reliance Industries Ltd.", "Oil Gas & Consumable Fuels", "INE002A01018");
    }

    @Test
    void shouldImportIntoConfiguredIndexWhenFileNameDiffersFromIndexName() {
        importAndAwaitCompletion();

        assertThat(activeMembers(NIFTY_FINANCIAL_SERVICES))
                .as("members of the index configured for ind_niftyfinancelist.csv")
                .containsExactlyInAnyOrder("HDFCBANK", "ICICIBANK", "SBIN");
    }

    @Test
    void shouldCloseMembershipOfSymbolDroppedFromIndexWhenFileNoLongerListsIt() {
        LocalDate today = LocalDate.now(IST);
        Integer niftyIt = marketIndexRepository.findIndexIdByIndexName(NIFTY_IT);
        List.of("HCLTECH", "INFY", "TCS", "WIPRO", "RELIANCE").forEach(symbol ->
                indexConstituentRepository.save(new IndexConstituent(niftyIt, symbol, today.minusMonths(6),
                        symbol + " Ltd.", TECH_INDUSTRY, "INE000A01010")));

        importAndAwaitCompletion();

        IndexConstituent reliance = indexConstituentRepository.findAll().stream()
                .filter(c -> c.getId().getIndexId().equals(niftyIt) && c.getId().getSymbol().equals("RELIANCE"))
                .findFirst()
                .orElseThrow();
        assertThat(reliance.getId().getValidFrom()).as("original valid_from kept").isEqualTo(today.minusMonths(6));
        assertThat(reliance.getValidTo()).as("RELIANCE closed today").isEqualTo(today);
        assertThat(indexConstituentRepository.findByIdIndexIdAndValidToIsNull(niftyIt))
                .as("remaining open Nifty IT memberships")
                .hasSize(4);
    }

    private List<String> activeMembers(String indexName) {
        Integer indexId = marketIndexRepository.findIndexIdByIndexName(indexName);
        return indexConstituentRepository.findByIdIndexIdAndValidToIsNull(indexId).stream()
                .map(c -> c.getId().getSymbol())
                .toList();
    }

    private void importAndAwaitCompletion() {
        try {
            indexConstituentService.importIndexConstituents().get(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for the index constituent import", e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("Index constituent import did not complete successfully", e);
        }
    }
}
