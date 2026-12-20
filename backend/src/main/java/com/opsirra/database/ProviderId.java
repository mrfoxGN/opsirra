package com.opsirra.database;

public record ProviderId(String value) {
    public ProviderId {
        if (value == null || !value.matches("[a-z][a-z0-9-]{1,39}"))
            throw new IllegalArgumentException("Invalid provider");
    }
}
