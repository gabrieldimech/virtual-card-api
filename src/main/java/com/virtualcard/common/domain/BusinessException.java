package com.virtualcard.common.domain;

/**
 * A rule of the business was broken, and the client should be told which. Features extend {@link NotFoundException}
 * or {@link ConflictException}, so the shared exception handler needs no knowledge of them.
 */
public abstract sealed class BusinessException extends RuntimeException permits NotFoundException, ConflictException {

    private final String code;
    private final String title;

    /**
     * @param code stable, machine-readable name of the problem, such as {@code card-not-found}
     * @param title short summary for people, the same for every occurrence
     */
    protected BusinessException(String code, String title, String message) {
        super(message);
        this.code = code;
        this.title = title;
    }

    public String code() {
        return code;
    }

    public String title() {
        return title;
    }
}
