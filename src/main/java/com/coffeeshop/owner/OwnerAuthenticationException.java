package com.coffeeshop.owner;

import com.coffeeshop.common.ApiException;
import org.springframework.http.HttpStatus;

public class OwnerAuthenticationException extends ApiException {

    public OwnerAuthenticationException() {
        super(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Valid owner credentials are required.");
    }
}
