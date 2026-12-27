package com.github.screener.controller;

import com.github.screener.service.EquityService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class EquityControllerTest {

    @Mock
    private EquityService equityService;

    @InjectMocks
    private EquityControllerImpl underTest;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(underTest)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void shouldReturnAcceptedAndCallServiceOnce() throws Exception {
        mockMvc.perform(post("/api/equities/import"))
                .andExpect(status().isAccepted());

        verify(equityService).importDailyEquityData();
    }

    @Test
    void shouldReturnInternalServerErrorWhenServiceThrows() throws Exception {
        doThrow(new RuntimeException("boom")).when(equityService).importDailyEquityData();

        mockMvc.perform(post("/api/equities/import"))
                .andExpect(status().isInternalServerError());
    }
}
