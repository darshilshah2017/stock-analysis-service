package com.github.screener.service;

public class BenchmarkDataNotFoundException extends RuntimeException {

    public BenchmarkDataNotFoundException(String message) {
        super(message);
    }
}