package com.example.demo.exception;

import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(NightWatchException.class)
    public ResponseEntity<Map<String, String>> handleNightWatchException(NightWatchException ex) {
        return ResponseEntity
                .status(ex.getErrorCode().getStatus())
                .body(Map.of("error", ex.getErrorCode().name()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, String>> handleMalformedJson(HttpMessageNotReadableException ex) {
        return ResponseEntity
                .badRequest()
                .body(Map.of("error", ErrorCode.MALFORMED_JSON.name()));
    }
}
