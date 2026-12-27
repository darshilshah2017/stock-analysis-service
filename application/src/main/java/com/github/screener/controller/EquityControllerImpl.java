package com.github.screener.controller;

import com.github.screener.service.EquityService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "Equity", description = "API for importing daily equity data")
public class EquityControllerImpl implements EquityController {

    private static final Logger logger = LoggerFactory.getLogger(EquityControllerImpl.class);

    private final EquityService equityService;

    public EquityControllerImpl(EquityService equityService) {
        this.equityService = equityService;
    }

    @Override
    @Operation(summary = "Import daily equity data",
            description = "Imports EQ-series rows from NSE full bhavcopy CSV files in the configured equity folder")
    public void importEquityData() {
        logger.info("Received request to import daily equity data");
        equityService.importDailyEquityData();
        logger.info("Processed import daily equity data request");
    }
}
