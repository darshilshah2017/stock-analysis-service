package com.github.screener.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

import java.io.Serializable;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;

@Entity
@Table(name = "index_constituent", schema = "stock_analysis")
public class IndexConstituent {

    @EmbeddedId
    private IndexConstituentId id;

    @Column(name = "ic_company_name")
    private String companyName;

    @Column(name = "ic_industry")
    private String industry;

    @Column(name = "ic_isin")
    private String isin;

    @Column(name = "ic_valid_to")
    private LocalDate validTo;

    @Column(name = "row_create_dt", updatable = false, nullable = false)
    private Instant rowCreateDt;

    protected IndexConstituent() {
    }

    public IndexConstituent(Integer indexId, String symbol, LocalDate validFrom,
                            String companyName, String industry, String isin) {
        this.id = new IndexConstituentId(indexId, symbol, validFrom);
        this.companyName = companyName;
        this.industry = industry;
        this.isin = isin;
    }

    public IndexConstituentId getId() {
        return id;
    }

    public String getCompanyName() {
        return companyName;
    }

    public String getIndustry() {
        return industry;
    }

    public String getIsin() {
        return isin;
    }

    public LocalDate getValidTo() {
        return validTo;
    }

    public Instant getRowCreateDt() {
        return rowCreateDt;
    }

    public void close(LocalDate validTo) {
        this.validTo = validTo;
    }

    @Embeddable
    public static class IndexConstituentId implements Serializable {
        @Column(name = "ic_index_id", nullable = false)
        private Integer indexId;

        @Column(name = "ic_symbol", nullable = false, length = 20)
        private String symbol;

        @Column(name = "ic_valid_from", nullable = false)
        private LocalDate validFrom;

        protected IndexConstituentId() {
        }

        public IndexConstituentId(Integer indexId, String symbol, LocalDate validFrom) {
            this.indexId = indexId;
            this.symbol = symbol;
            this.validFrom = validFrom;
        }

        public Integer getIndexId() {
            return indexId;
        }

        public String getSymbol() {
            return symbol;
        }

        public LocalDate getValidFrom() {
            return validFrom;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof IndexConstituentId that)) return false;
            return Objects.equals(indexId, that.indexId)
                    && Objects.equals(symbol, that.symbol)
                    && Objects.equals(validFrom, that.validFrom);
        }

        @Override
        public int hashCode() {
            return Objects.hash(indexId, symbol, validFrom);
        }
    }

    @PrePersist
    protected void onPersist() {
        if (rowCreateDt == null) {
            rowCreateDt = Instant.now();
        }
    }
}
