package com.virtualcard.common.domain;

/** Something the client asked for does not exist. */
public abstract non-sealed class NotFoundException extends BusinessException {

    protected NotFoundException(String code, String title, String message) {
        super(code, title, message);
    }
}
