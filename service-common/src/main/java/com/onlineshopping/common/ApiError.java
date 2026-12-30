package com.onlineshopping.common;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;

public record ApiError(int status, String error, String message, Map<String, String> fields) {
    public static ApiError of(HttpStatusCode code, String message) {
        return of(code, message, Map.of());
    }

    public static ApiError of(HttpStatusCode code, String message, Map<String, String> fields) {
        HttpStatus status = HttpStatus.resolve(code.value());
        return new ApiError(code.value(), status == null ? "Error" : status.getReasonPhrase(), message, fields);
    }
}
