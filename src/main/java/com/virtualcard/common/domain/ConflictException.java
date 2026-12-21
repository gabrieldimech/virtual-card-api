package com.virtualcard.common.domain;

/** The request is valid, but conflicts with the current state, such as a closed card or a reused key. */
public abstract non-sealed class ConflictException extends BusinessException {

    protected ConflictException(String code, String title, String message) {
        super(code, title, message);
    }
}
